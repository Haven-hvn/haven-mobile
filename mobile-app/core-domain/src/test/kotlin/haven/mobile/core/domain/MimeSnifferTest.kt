package haven.mobile.core.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The sniff fallback rules (todo.md): metadata wins, magic bytes second, a miss
 * changes nothing. Inputs here are decrypted plaintext heads — the only bytes a
 * caller may pass.
 */
class MimeSnifferTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `ID3-headed bytes present as audio`() {
        val head = bytes(0x49, 0x44, 0x33, 0x03, 0x00, 0x00) // "ID3"
        assertEquals("audio/mpeg", MimeSniffer.sniffMime(head))
        assertEquals(MediaKind.AUDIO, MimeSniffer.sniffKind(head))
    }

    @Test
    fun `raw MP3 frame sync presents as audio`() {
        // 0xFB = sync(111) + version 11 (MPEG1) + layer 01 (Layer III) + no CRC.
        assertEquals(MediaKind.AUDIO, MimeSniffer.sniffKind(bytes(0xFF, 0xFB, 0x90, 0x00)))
    }

    @Test
    fun `reserved MP3 version or layer bits do not false-positive`() {
        // 0xF3: version bits 10 is fine, but construct reserved cases explicitly:
        // version 01 -> (b1 shr 3) and 3 == 1 with sync bits set: 111_01_00_0 = 0xE8.
        assertNull(MimeSniffer.sniffKind(bytes(0xFF, 0xE8, 0x00)))
        // layer 00 reserved: 111_11_00_0 = 0xF8.
        assertNull(MimeSniffer.sniffKind(bytes(0xFF, 0xF8, 0x00)))
    }

    @Test
    fun `known catalogue kind always wins over contradictory magic`() {
        val mp3Head = bytes(0x49, 0x44, 0x33)
        assertEquals(MediaKind.VIDEO, MimeSniffer.presentationKind(MediaKind.VIDEO, mp3Head))
        assertEquals(MediaKind.IMAGE, MimeSniffer.presentationKind(MediaKind.IMAGE, mp3Head))
        assertEquals(MediaKind.DOCUMENT, MimeSniffer.presentationKind(MediaKind.DOCUMENT, mp3Head))
    }

    @Test
    fun `FILE catalogue kind takes the sniffed kind`() {
        assertEquals(MediaKind.AUDIO, MimeSniffer.presentationKind(MediaKind.FILE, bytes(0x49, 0x44, 0x33)))
        assertEquals(MediaKind.DOCUMENT, MimeSniffer.presentationKind(MediaKind.FILE, bytes(0x25, 0x50, 0x44, 0x46)))
    }

    @Test
    fun `unknown bytes stay FILE`() {
        val head = bytes(0x10, 0x22, 0x7E, 0x01, 0x99, 0x42)
        assertNull(MimeSniffer.sniffMime(head))
        assertEquals(MediaKind.FILE, MimeSniffer.presentationKind(MediaKind.FILE, head))
    }

    @Test
    fun `truncated inputs do not crash and do not classify`() {
        assertNull(MimeSniffer.sniffMime(ByteArray(0)))
        assertNull(MimeSniffer.sniffMime(bytes(0x49)))
        assertNull(MimeSniffer.sniffMime(bytes(0x49, 0x44)))
        assertNull(MimeSniffer.sniffKind(bytes(0xFF)))
        // RIFF without the WAVE form type at offset 8 is not WAV.
        assertNull(MimeSniffer.sniffMime(bytes(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0)))
    }

    @Test
    fun `container signatures`() {
        assertEquals("video/mp4", MimeSniffer.sniffMime(bytes(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)))
        assertEquals("audio/mp4", MimeSniffer.sniffMime(bytes(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x4D, 0x34, 0x41, 0x20)))
        assertEquals(MediaKind.VIDEO, MimeSniffer.sniffKind(bytes(0x1A, 0x45, 0xDF, 0xA3)))
        assertEquals(MediaKind.AUDIO, MimeSniffer.sniffKind(bytes(0x66, 0x4C, 0x61, 0x43))) // fLaC
        assertEquals(MediaKind.AUDIO, MimeSniffer.sniffKind(bytes(0x4F, 0x67, 0x67, 0x53))) // OggS
    }

    @Test
    fun `image and document signatures`() {
        assertEquals(MediaKind.IMAGE, MimeSniffer.sniffKind(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals(MediaKind.IMAGE, MimeSniffer.sniffKind(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals(MediaKind.IMAGE, MimeSniffer.sniffKind(bytes(0x47, 0x49, 0x46, 0x38)))
        assertEquals(MediaKind.DOCUMENT, MimeSniffer.sniffKind(bytes(0x25, 0x50, 0x44, 0x46)))
        // Zip sniffs as a zip but presents as a file, exactly as a miss would.
        assertEquals(MediaKind.FILE, MimeSniffer.sniffKind(bytes(0x50, 0x4B, 0x03, 0x04)))
    }
}
