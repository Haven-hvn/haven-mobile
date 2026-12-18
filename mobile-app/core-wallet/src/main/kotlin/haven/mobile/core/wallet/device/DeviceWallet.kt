package haven.mobile.core.wallet.device

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.domain.error.HavenError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.web3j.crypto.MnemonicUtils
import org.web3j.crypto.Sign
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * This device's own wallet, ported from haven-wear's WatchWallet: created
 * silently on first use, signs only Haven gate requests (plus the personal
 * sign XMTP needs), and never sends transactions — so it needs no ETH and
 * never opens a wallet app. Gate tokens must be held by its address; the
 * existing WalletConnect identities keep working alongside it.
 */
@Singleton
class DeviceWallet @Inject constructor(
    @ApplicationContext context: Context,
    private val vault: DeviceEntropyVault,
) {
    private val prefs = context.getSharedPreferences("device_wallet", Context.MODE_PRIVATE)
    private val lock = Mutex()

    private val _address = MutableStateFlow(prefs.getString(KEY_ADDRESS, null))
    val address: StateFlow<String?> = _address.asStateFlow()

    /** True when a device wallet already exists (never creates one). */
    fun hasWallet(): Boolean = vault.exists()

    /** Creates the device wallet if absent, and returns its address. Idempotent. */
    suspend fun ensureCreated(): String = withContext(Dispatchers.Default) {
        lock.withLock {
            if (!vault.exists()) {
                val entropy = ByteArray(WalletKeys.ENTROPY_BYTES).also { SecureRandom().nextBytes(it) }
                try {
                    vault.store(entropy)
                } finally {
                    entropy.fill(0)
                }
            }
            val derived = vault.withEntropy { WalletKeys.address(it) }
            if (derived != _address.value) {
                prefs.edit().putString(KEY_ADDRESS, derived).apply()
                _address.value = derived
            }
            derived
        }
    }

    suspend fun signTypedDataV4(json: String, chainId: Long): Result<String> =
        withContext(Dispatchers.Default) {
            runCatching {
                val signer = address.value ?: ensureCreated()
                runCatching { HavenTypedDataPolicy.check(json, chainId, signer) }
                    .getOrElse { throw HavenError.SigningFailed("This device only signs Haven unlock requests.", it) }
                vault.withEntropy { entropy -> WalletKeys.withKeyPair(entropy) { WalletKeys.signTypedData(json, it) } }
            }
        }

    /** EIP-191 personal_sign for this device's address (XMTP identity proof). */
    suspend fun signMessage(message: String): Result<String> =
        withContext(Dispatchers.Default) {
            runCatching {
                ensureCreated()
                vault.withEntropy { entropy ->
                    WalletKeys.withKeyPair(entropy) { keyPair ->
                        val sig = Sign.signMessage(message.toByteArray(Charsets.UTF_8), keyPair, true)
                        "0x" + (sig.r + sig.s + sig.v).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                    }
                }
            }
        }

    /**
     * The 12 recovery words. Callers must have confirmed the screen lock first
     * and must keep the result on a FLAG_SECURE screen, off the clipboard and
     * out of logs, mirroring haven-wear's recovery screen rules.
     */
    suspend fun recoveryWords(): List<String> = withContext(Dispatchers.Default) {
        vault.withEntropy { entropy ->
            WalletKeys.words(entropy).also { check(MnemonicUtils.validateMnemonic(it.joinToString(" "))) }
        }
    }

    private companion object {
        const val KEY_ADDRESS = "address"
    }
}
