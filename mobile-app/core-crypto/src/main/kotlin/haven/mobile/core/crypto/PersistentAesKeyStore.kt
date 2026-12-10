package haven.mobile.core.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject

/**
 * Durable copy of [AesKeyCache] entries (walletPieceKey -> content key), so a
 * v1/legacy unlock signed yesterday still opens after process death without a
 * fresh signature — the in-memory cache alone dropped it on restart.
 * One AES-256-GCM file under noBackupFilesDir, encrypted with a non-extractable
 * AndroidKeyStore key (mirrors KeystoreEpochStore); corrupt <=> empty.
 */
interface PersistentAesKeyStore {
    fun load(): Map<String, ByteArray>
    fun save(entries: Map<String, ByteArray>)
}

class KeystoreAesKeyStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : PersistentAesKeyStore {

    override fun load(): Map<String, ByteArray> = runCatching {
        val file = file() ?: return emptyMap()
        if (!file.isFile || file.length() == 0L) return emptyMap()
        val plain = decrypt(file.readBytes())
        val obj = JSONObject(plain.toString(Charsets.UTF_8))
        val out = mutableMapOf<String, ByteArray>()
        obj.keys().forEach { k ->
            Base64.getDecoder().decode(obj.getString(k))?.let { out[k] = it }
        }
        out
    }.getOrDefault(emptyMap())

    override fun save(entries: Map<String, ByteArray>) {
        runCatching {
            val file = file() ?: return
            if (entries.isEmpty()) { file.delete(); return }
            val obj = JSONObject()
            entries.forEach { (k, v) -> obj.put(k, Base64.getEncoder().encodeToString(v)) }
            file.parentFile?.mkdirs()
            val sealed = encrypt(obj.toString().toByteArray(Charsets.UTF_8))
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(sealed)
            if (!tmp.renameTo(file)) { file.writeBytes(sealed); runCatching { tmp.delete() } }
        }
    }

    private fun file(): File? {
        val base = context.noBackupFilesDir ?: context.filesDir
        return File(File(base, "aes-keys"), "keys.enc")
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey as SecretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun decrypt(sealed: ByteArray): ByteArray {
        require(sealed.size > 12) { "aes key file too short" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), javax.crypto.spec.GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
        return cipher.doFinal(sealed.copyOfRange(12, sealed.size))
    }

    private companion object { const val KEY_ALIAS = "haven-aes-keys-v1" }
}
