package haven.mobile.core.xmtp

import haven.mobile.core.wallet.WalletSession
import org.xmtp.android.library.SignedData
import org.xmtp.android.library.SigningKey
import org.xmtp.android.library.libxmtp.IdentityKind
import org.xmtp.android.library.libxmtp.PublicIdentity

/**
 * XMTP identity = the connected wallet. The SDK asks for an ECDSA signature
 * over its identity-request text; the wallet answers with `personal_sign`
 * via [WalletSession.signMessage] (the same delegate-swap path typed-data
 * signing uses). Because the XMTP identity IS the wallet address, the room
 * agent judges feed replies by this wallet's actual holdings — an ephemeral
 * key (web3-desktop's model) would be judged as holding nothing.
 *
 * First-ever client creation prompts the wallet; later launches use
 * `Client.build` and never touch the signer.
 */
class WalletSigningKey(
    private val walletSession: WalletSession,
    address: String,
) : SigningKey {

    override val publicIdentity: PublicIdentity =
        PublicIdentity(IdentityKind.ETHEREUM, address.lowercase())

    override suspend fun sign(message: String): SignedData {
        val hex = walletSession.signMessage(message).getOrThrow()
        return SignedData(rawData = hexToBytes(hex))
    }

    companion object {
        internal fun hexToBytes(hex: String): ByteArray {
            val clean = hex.removePrefix("0x")
            require(clean.length % 2 == 0) { "odd-length hex signature" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
    }
}
