package haven.mobile.core.xmtp

import android.content.Context
import java.io.File
import java.security.SecureRandom

/**
 * The SQLCipher key for XMTP's on-device database, generated once and kept
 * in app-private storage. Per-wallet isolation comes from [dbDirectory]
 * (one directory per wallet address), not from separate keys — the key only
 * has to keep other apps out of the database file.
 */
object XmtpDbKeyStore {

    private const val KEY_FILE = "xmtp_db_key.bin"
    private const val KEY_BYTES = 32

    fun dbKey(context: Context): ByteArray {
        val file = File(context.filesDir, KEY_FILE)
        val existing = runCatching { file.readBytes() }.getOrNull()
        if (existing != null && existing.size == KEY_BYTES) return existing
        val fresh = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        runCatching {
            file.writeBytes(fresh)
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
        return fresh
    }

    /** Per-wallet XMTP database directory (the SDK appends `<env>-<inboxId>.db3`). */
    fun dbDirectory(context: Context, walletAddressLower: String): String =
        File(context.filesDir, "xmtp_db/$walletAddressLower").apply { mkdirs() }.absolutePath
}
