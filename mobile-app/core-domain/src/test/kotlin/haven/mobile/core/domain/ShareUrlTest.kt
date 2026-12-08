package haven.mobile.core.domain

import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The share link, pinned to the dapp's route: haven-dapp's `/watch` page reads `v` as the
 * Arkiv entity key, and its publish handoff builds `<origin>/watch?v=<entityKey>`. The phone
 * app targets the deployed origin.
 */
class ShareUrlTest {

    @Test
    fun `share url is the dapp watch route keyed by the entity address`() {
        val item = MediaItem(
            id = "0xAbC123",
            kind = MediaKind.VIDEO,
            owner = "0xowner",
            title = "T",
            description = null,
            mimeType = null,
            fileExtension = null,
            filenameHint = null,
            sizeBytes = null,
            createdAt = Instant.parse("2026-01-01T00:00:00Z"),
            createdAtBlock = 1,
            expiresAtBlock = null,
            pieceRef = null,
            filecoinCid = null,
            encryptedCid = null,
            cidHash = null,
            gate = null,
            isEncrypted = false,
            encryptionMetadata = null,
            cidEncryptionMetadata = null,
            attestation = null,
            arkivStatus = ArkivStatus.FRESH,
            contentCacheStatus = ContentCacheStatus.UNCACHED,
            lastAccessedAt = null,
        )

        assertEquals(
            "https://haven-dapp.pinme.dev/watch?v=0xAbC123",
            item.shareUrl(),
        )
    }
}
