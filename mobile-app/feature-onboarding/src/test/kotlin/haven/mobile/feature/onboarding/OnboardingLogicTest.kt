package haven.mobile.feature.onboarding

import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.TokenGate
import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OnboardingLogicTest {

    // friendlyConnectError: wallet plumbing failures never reach the reader raw.

    @Test
    fun `unconfigured build reads as our fault, not build instructions`() {
        assertEquals(
            "Wallet connections aren't available in this build of OpenFileBot.",
            friendlyConnectError("AppKitNotInitialized: missing projectId"),
        )
    }

    @Test
    fun `address-less wallet gets a try-another-wallet sentence`() {
        assertEquals(
            "That wallet didn't return an address. Try another wallet.",
            friendlyConnectError("NoAddressReturned"),
        )
    }

    @Test
    fun `unreadable signature asks for a retry`() {
        assertEquals(
            "The signature came back in a form OpenFileBot couldn't read. Please try again.",
            friendlyConnectError("InvalidSignatureFormat"),
        )
    }

    @Test
    fun `silent wallet names the wallet app as the next step`() {
        assertEquals(
            "Your wallet didn't respond. Open the wallet app and approve the connection.",
            friendlyConnectError("ConnectFailed: wallet not connected"),
        )
    }

    @Test
    fun `the real WalletError messages map to their sentences`() {
        // WalletSessionImpl's own message texts (post-cleanup): each must land on
        // its friendly branch, never fall through to the generic sentence.
        assertEquals(
            "Wallet connections aren't available in this build of OpenFileBot.",
            friendlyConnectError("Wallet connections aren't available in this build of OpenFileBot."),
        )
        assertEquals(
            "The signature came back in a form OpenFileBot couldn't read. Please try again.",
            friendlyConnectError("Invalid signature format — expected 0x + 130 hex chars"),
        )
        assertEquals(
            "Your wallet didn't respond. Open the wallet app and approve the connection.",
            friendlyConnectError("Wallet not connected — no session was approved in time."),
        )
    }

    @Test
    fun `anything else gets the generic connect sentence`() {
        assertEquals(
            "Couldn't connect to your wallet. Please try again.",
            friendlyConnectError("some underlying transport detail"),
        )
    }

    // epochBucketKey: only sealed v3 items sharing gate+epoch+threshold
    // collapse into the one pre-library signature.

    private val gate = TokenGate(chain = "BaseMainnet", tokenAddress = "0xAbC", threshold = 1.0)

    private fun sealed(version: Long, epoch: Long? = 7L, attributeGateType: Long? = null) =
        GateMetadata.Sealed(
            version = version,
            encryptedAesKey = "key",
            threshold = " 25 ",
            epoch = epoch,
            attributeGateType = attributeGateType,
        )

    private fun item(metadata: GateMetadata?, gate: TokenGate? = this.gate) = MediaItem(
        id = "1",
        kind = MediaKind.VIDEO,
        owner = "0xabc",
        title = "Title",
        description = null,
        mimeType = "video/mp4",
        fileExtension = ".mp4",
        filenameHint = null,
        sizeBytes = null,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        createdAtBlock = 1L,
        expiresAtBlock = null,
        pieceRef = null,
        filecoinCid = null,
        encryptedCid = null,
        cidHash = null,
        gate = gate,
        isEncrypted = true,
        encryptionMetadata = metadata,
        cidEncryptionMetadata = null,
        attestation = null,
        arkivStatus = ArkivStatus.FRESH,
        contentCacheStatus = ContentCacheStatus.UNCACHED,
        lastAccessedAt = null,
    )

    @Test
    fun `sealed v3 items key by gate, epoch and trimmed threshold`() {
        assertEquals(
            "basemainnet:0xabc:7:25",
            epochBucketKey(item(sealed(version = 3L))),
        )
    }

    @Test
    fun `missing epoch keys as none, distinct from epoch zero`() {
        assertEquals(
            "basemainnet:0xabc:none:25",
            epochBucketKey(item(sealed(version = 3L, epoch = null))),
        )
        assertEquals(
            "basemainnet:0xabc:0:25",
            epochBucketKey(item(sealed(version = 3L, epoch = 0L))),
        )
    }

    @Test
    fun `v1 seals, conflicting gate types, gateless and unsealed items are excluded`() {
        assertNull(epochBucketKey(item(sealed(version = 1L))))
        assertNull(epochBucketKey(item(sealed(version = 3L, attributeGateType = 1L))))
        assertNull(epochBucketKey(item(sealed(version = 3L), gate = null)))
        assertNull(epochBucketKey(item(metadata = null)))
    }
}
