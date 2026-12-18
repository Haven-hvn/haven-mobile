package haven.mobile.core.wallet

import haven.mobile.core.wallet.device.HavenTypedDataPolicy
import haven.mobile.core.wallet.device.WalletKeys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.crypto.StructuredDataEncoder

/**
 * Ported from haven-wear's WalletKeysTest (canister-digest vectors dropped:
 * core-wallet must not depend on core-haven-aol). The BIP-39/44 vector and
 * signature recovery pin the device key to standard Ethereum behaviour.
 */
class DeviceWalletKeysTest {

    private val zeroEntropy = ByteArray(16)
    private val address = "0x9858effd232b4033e47d90003d41ec34ecaeda94"
    private val transportHex = "0x" + ByteArray(48) { (it * 7 + 1).toByte() }
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun v1Json(evmAddress: String = address, chainId: Long = 1L, domain: String = "HavenAOL") = """
        {"types":{"EIP712Domain":[{"name":"name","type":"string"},{"name":"chainId","type":"uint256"},{"name":"verifyingContract","type":"address"}],
        "GateRequest":[{"name":"evmAddress","type":"address"},{"name":"transportPublicKey","type":"bytes"},{"name":"nonce","type":"uint256"}]},
        "primaryType":"GateRequest",
        "domain":{"name":"$domain","chainId":$chainId,"verifyingContract":"0x0000000000000000000000000000000000000000"},
        "message":{"evmAddress":"$evmAddress","transportPublicKey":"$transportHex","nonce":"1"}}
    """.trimIndent()

    @Test
    fun `all-zero entropy is the standard abandon-about phrase`() {
        assertEquals(List(11) { "abandon" } + "about", WalletKeys.words(zeroEntropy))
    }

    @Test
    fun `abandon-about derives the well-known m-44-60-0-0-0 address`() {
        assertEquals(address, WalletKeys.address(zeroEntropy))
        assertEquals("0x9858EfFD232B4033E47d90003D41EC34EcaEda94", WalletKeys.checksum(WalletKeys.address(zeroEntropy)))
    }

    @Test
    fun `entropy of the wrong size is refused`() {
        assertThrows(IllegalArgumentException::class.java) { WalletKeys.phrase(ByteArray(32)) }
    }

    @Test
    fun `signature is 65 bytes, v in 27-28, and recovers to the device address`() {
        val json = v1Json()
        val sigHex = WalletKeys.withKeyPair(zeroEntropy) { WalletKeys.signTypedData(json, it) }
        assertTrue(sigHex.startsWith("0x") && sigHex.length == 132)
        val sig = hex(sigHex.removePrefix("0x"))
        val v = sig[64].toInt() and 0xFF
        assertTrue(v == 27 || v == 28)
        val recovered = Sign.signedMessageHashToKey(
            StructuredDataEncoder(json).hashStructuredData(),
            Sign.SignatureData(sig[64], sig.copyOfRange(0, 32), sig.copyOfRange(32, 64)),
        )
        assertEquals(address, "0x" + Keys.getAddress(recovered))
    }

    @Test
    fun `policy accepts Haven gate requests for the signer`() {
        HavenTypedDataPolicy.check(v1Json(), 1L, address)
        HavenTypedDataPolicy.check(v1Json(evmAddress = address.uppercase().replace("0X", "0x")), 1L, address)
    }

    @Test
    fun `policy refuses anything else`() {
        val permit = """{"types":{"EIP712Domain":[],"Permit":[]},"primaryType":"Permit","domain":{"name":"USD Coin","chainId":1},"message":{"evmAddress":"$address"}}"""
        assertThrows(IllegalArgumentException::class.java) { HavenTypedDataPolicy.check(permit, 1L, address) }
        assertThrows(IllegalArgumentException::class.java) { HavenTypedDataPolicy.check(v1Json(domain = "Seaport"), 1L, address) }
        assertThrows(IllegalArgumentException::class.java) { HavenTypedDataPolicy.check(v1Json(chainId = 10L), 1L, address) }
        assertThrows(IllegalArgumentException::class.java) {
            HavenTypedDataPolicy.check(v1Json(evmAddress = "0x" + "11".repeat(20)), 1L, address)
        }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
