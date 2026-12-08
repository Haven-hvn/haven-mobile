package haven.mobile.feature.library

import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.TokenGate
import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The locked card's chest must land where buying this item's gate asset happens:
 * drip premieres trade on Launches (filtered by gate token, since a locked item's
 * title is deliberately unknown to the reader), everything else at Communities.
 */
class LockedUnlockTargetTest {

    private val token = "0x1111111111111111111111111111111111111111"
    private val gateToken = "0x2222222222222222222222222222222222222222"

    @Test
    fun `sealed drip premiere goes to launches filtered by its token`() {
        val sealed = GateMetadata.Sealed(
            version = 4, encryptedAesKey = "K", cid = "c", chain = "BaseMainnet",
            tokenAddress = token, threshold = "5", epoch = 670, marketCapTarget = 12,
        )
        assertEquals(
            LockedUnlockTarget.Launches(query = token),
            item(encryptionMetadata = sealed).lockedUnlockTarget(),
        )
    }

    @Test
    fun `entity gate token wins over the sealed token, like the pump sheet`() {
        val sealed = GateMetadata.Sealed(
            version = 4, encryptedAesKey = "K", cid = "c", chain = "BaseMainnet",
            tokenAddress = token, threshold = "5", epoch = 670, marketCapTarget = 12,
        )
        val gate = TokenGate(chain = "eip155:8453", tokenAddress = gateToken, threshold = 1.0)
        assertEquals(
            LockedUnlockTarget.Launches(query = gateToken),
            item(encryptionMetadata = sealed, gate = gate).lockedUnlockTarget(),
        )
    }

    @Test
    fun `legacy v4 goes to launches by its gate-json token`() {
        val v4 = GateMetadata.V4(
            epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1),
            gateReference = "", tokenAddress = token, chain = "BaseMainnet",
        )
        assertEquals(
            LockedUnlockTarget.Launches(query = token),
            item(encryptionMetadata = v4).lockedUnlockTarget(),
        )
    }

    @Test
    fun `legacy v4 on the cid layer only still counts as a premiere`() {
        val v4 = GateMetadata.V4(
            epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1),
            gateReference = token,
        )
        val target = item(cidEncryptionMetadata = v4).lockedUnlockTarget()
        assertTrue(target is LockedUnlockTarget.Launches)
        assertEquals(token, (target as LockedUnlockTarget.Launches).query)
    }

    @Test
    fun `drip without any token still goes to launches, unfiltered`() {
        val v4 = GateMetadata.V4(epochId = 1, marketCapTargetUsd = 5_000_000, wrappedKey = byteArrayOf(1), gateReference = "")
        assertEquals(
            LockedUnlockTarget.Launches(query = null),
            item(encryptionMetadata = v4).lockedUnlockTarget(),
        )
    }

    @Test
    fun `sealed v1 and v3 gates are community holdings, not premieres`() {
        val gate = TokenGate(chain = "eip155:8453", tokenAddress = gateToken, threshold = 1.0)
        assertEquals(
            LockedUnlockTarget.Communities,
            item(encryptionMetadata = GateMetadata.Sealed(version = 3, encryptedAesKey = "K", epoch = 670), gate = gate)
                .lockedUnlockTarget(),
        )
        assertEquals(
            LockedUnlockTarget.Communities,
            item(encryptionMetadata = GateMetadata.V1(wrappedKey = byteArrayOf(1), nonce = "n"), gate = gate)
                .lockedUnlockTarget(),
        )
    }

    @Test
    fun `plain gate with no drip metadata goes to communities`() {
        val gate = TokenGate(chain = "eip155:8453", tokenAddress = gateToken, threshold = 1.0)
        assertEquals(
            LockedUnlockTarget.Communities,
            item(gate = gate).lockedUnlockTarget(),
        )
    }

    private fun item(
        encryptionMetadata: GateMetadata? = null,
        cidEncryptionMetadata: GateMetadata? = null,
        gate: TokenGate? = null,
    ) = MediaItem(
        id = "0xabc",
        kind = MediaKind.VIDEO,
        owner = "0xowner",
        title = "Secret premiere",
        description = null,
        mimeType = "video/mp4",
        fileExtension = ".mp4",
        filenameHint = "premiere.mp4",
        sizeBytes = null,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        createdAtBlock = 1,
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
        feedLocked = true,
    )
}
