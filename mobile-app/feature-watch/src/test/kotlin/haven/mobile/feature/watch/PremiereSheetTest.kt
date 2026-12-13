package haven.mobile.feature.watch

import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.TokenGate
import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Method 4 must surface a notice plus in-app trading — never a bare decrypt error.
 * These pin the sheet's pure inputs: V4 detection and token/chain resolution for
 * the trade panel.
 */
class PremiereSheetTest {

    @Test
    fun `non-premiere items have no premiere sheet`() {
        assertNull(item(encryptionMetadata = null).premiereGate())
    }

    @Test
    fun `v1 gates have no premiere sheet`() {
        val v1 = GateMetadata.V1(wrappedKey = byteArrayOf(1), nonce = "n")
        assertNull(item(encryptionMetadata = v1).premiereGate())
    }

    @Test
    fun `v4 resolves token from entity gate attrs`() {
        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        val gate = TokenGate(chain = "eip155:8453", tokenAddress = "0xabcDEF1234567890abcdef1234567890ABCDEF12", threshold = 1.0)
        val pump = item(encryptionMetadata = v4, gate = gate).premiereGate()
        assertNotNull(pump)
        assertEquals(5_000_000, pump!!.targetUsd)
        assertEquals(HavenChain.BASE_MAINNET, pump.chain)
        assertEquals("0xabcDEF1234567890abcdef1234567890ABCDEF12", pump.tokenAddress)
    }

    @Test
    fun `v4 falls back to gate-json tokenAddress`() {
        val v4 = GateMetadata.V4(
            epochId = 1,
            marketCapTargetUsd = 1_000_000,
            wrappedKey = byteArrayOf(1),
            gateReference = "",
            tokenAddress = "0x1111111111111111111111111111111111111111",
            chain = "BaseMainnet",
        )
        val pump = item(encryptionMetadata = v4, gate = null).premiereGate()
        assertNotNull(pump)
        assertEquals("0x1111111111111111111111111111111111111111", pump!!.tokenAddress)
        assertEquals(HavenChain.BASE_MAINNET, pump.chain)
    }

    @Test
    fun `v4 without any token still shows the notice, minus trading`() {
        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 1_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        val pump = item(encryptionMetadata = v4, gate = null).premiereGate()
        assertNotNull(pump)
        assertNull(pump!!.tokenAddress)
        assertNull(pump.chain)
    }

    @Test
    fun `sealed v4 premieres get an unlockable reserve-unit sheet`() {
        val sealed = GateMetadata.Sealed(
            version = 4, encryptedAesKey = "K", cid = "c", chain = "BaseMainnet",
            tokenAddress = "0x1111111111111111111111111111111111111111", threshold = "5",
            epoch = 670, marketCapTarget = 12, oracleAddress = "0xbond",
        )
        val pump = item(encryptionMetadata = sealed, gate = null).premiereGate(current = java.math.BigInteger.valueOf(3))
        assertNotNull(pump)
        assertTrue(pump!!.unlockable)
        assertEquals(PremiereTargetUnit.RESERVE_ETH, pump.unit)
        assertEquals("12 ETH", pump.targetLabel)
        assertEquals("3 ETH of 12 ETH", pump.progressLabel)
        assertEquals(HavenChain.BASE_MAINNET, pump.chain)
        assertEquals("0x1111111111111111111111111111111111111111", pump.tokenAddress)
    }

    @Test
    fun `sealed v4 premieres auto-recheck only once the canister has answered`() {
        val sealed = GateMetadata.Sealed(version = 4, encryptedAesKey = "K", marketCapTarget = 12)
        // No live cap reported yet: stays manual, so an offline reader is never
        // bounced off the sheet onto a network error every interval.
        assertFalse(item(encryptionMetadata = sealed).premiereGate()!!.autoRechecks())
        val reached = item(encryptionMetadata = sealed)
            .premiereGate(current = java.math.BigInteger.valueOf(3))!!
        assertTrue(reached.autoRechecks())

        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        assertFalse(item(encryptionMetadata = v4).premiereGate()!!.autoRechecks())
        assertTrue(PREMIERE_RECHECK_INTERVAL_MS > 0)
    }

    @Test
    fun `sealed v1 and v3 are not premieres`() {
        val v3 = GateMetadata.Sealed(version = 3, encryptedAesKey = "K", epoch = 670)
        assertNull(item(encryptionMetadata = v3).premiereGate())
    }

    @Test
    fun `legacy V4 keeps USD labels and never unlocks in-app`() {
        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        val pump = item(encryptionMetadata = v4, gate = null).premiereGate()!!
        assertFalse(pump.unlockable)
        assertEquals("$5M", pump.targetLabel)
        assertNull(pump.progressLabel)
    }

    @Test
    fun `content gate wins over cid gate`() {
        val content = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5, wrappedKey = byteArrayOf(1), gateReference = "")
        val cid = GateMetadata.V4(epochId = 2, marketCapTargetUsd = 9, wrappedKey = byteArrayOf(2), gateReference = "")
        assertEquals(content, item(encryptionMetadata = content, cidEncryptionMetadata = cid).premiereV4Gate())
    }

    @Test
    fun `feed-locked premieres are not blocked from the premiere sheet`() {
        // The exception that lets a non-holder reach trading: the sheet is public
        // premiere surface (the Launches tab already shows title and token), and it
        // stages nothing. Every other feed-locked item still lands on NotFound.
        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        assertFalse(item(encryptionMetadata = v4, feedLocked = true).watchBlocked())

        val sealed = GateMetadata.Sealed(version = 4, encryptedAesKey = "K", marketCapTarget = 12)
        assertFalse(item(encryptionMetadata = sealed, feedLocked = true).watchBlocked())
    }

    @Test
    fun `feed-locked non-premiere items are not blocked either`() {
        // feedLocked is a read-only holdings heuristic (failed balance reads and
        // unenabled chains masquerade as "not held"); the signed Haven-AOL
        // unlock is the authority, so the viewer must let staging reach it.
        // Blocking here starved misclassified items of any playback path.
        val gate = TokenGate(chain = "eip155:8453", tokenAddress = "0x1111111111111111111111111111111111111111", threshold = 1.0)
        assertFalse(item(gate = gate, feedLocked = true).watchBlocked())
        assertFalse(item(feedLocked = true).watchBlocked())
    }

    @Test
    fun `unlocked items are never blocked`() {
        assertFalse(item().watchBlocked())
        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        assertFalse(item(encryptionMetadata = v4).watchBlocked())
    }

    @Test
    fun `shortAddress keeps short tokens intact`() {
        assertEquals("0xabc", shortAddress("0xabc"))
        assertEquals("0x123456…abcdef", shortAddress("0x1234567890abcdef"))
    }

    @Test
    fun `formatUsdCompact mirrors the dapp`() {
        assertEquals("$1.5M", formatUsdCompact(1_500_000))
        assertEquals("$5M", formatUsdCompact(5_000_000))
        assertEquals("$800K", formatUsdCompact(800_000))
        assertEquals("$950", formatUsdCompact(950))
        assertEquals("$2.5B", formatUsdCompact(2_500_000_000))
    }

    private fun item(
        encryptionMetadata: GateMetadata? = null,
        cidEncryptionMetadata: GateMetadata? = null,
        gate: TokenGate? = null,
        feedLocked: Boolean = false,
    ) = MediaItem(
        id = "1",
        kind = MediaKind.VIDEO,
        owner = "0xabc",
        title = "Premiere",
        description = null,
        mimeType = "video/mp4",
        fileExtension = ".mp4",
        filenameHint = "premiere.mp4",
        sizeBytes = null,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        createdAtBlock = null,
        expiresAtBlock = null,
        pieceRef = null,
        filecoinCid = null,
        encryptedCid = null,
        cidHash = null,
        gate = gate,
        isEncrypted = true,
        encryptionMetadata = encryptionMetadata,
        cidEncryptionMetadata = cidEncryptionMetadata,
        attestation = null,
        arkivStatus = ArkivStatus.FRESH,
        contentCacheStatus = ContentCacheStatus.UNCACHED,
        lastAccessedAt = null,
        feedLocked = feedLocked,
    )
}
