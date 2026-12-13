package haven.mobile.feature.library

import cloud.filecoin.foc.cache.FocChain
import cloud.filecoin.foc.cache.PieceRef
import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins [OfflinePackPlanner]'s exact wallet-signature estimation against `HavenAolImpl`'s
 * batch grouping rules, so the disclosure dialog never under-promises or over-prompts.
 */
class OfflinePackPlannerTest {

    @Test
    fun `v3 items in the same epoch bucket cost exactly one signature`() {
        val items = (1..12).map { idx ->
            mediaItem(
                id = "v3-$idx",
                encrypted = true,
                meta = GateMetadata.Sealed(
                    version = 3,
                    encryptedAesKey = "enc-$idx",
                    cid = "cid-$idx",
                    chain = "eip155:11155111", // normalizes to EthSepolia
                    tokenAddress = "0xTokenA",
                    threshold = "100",
                    epoch = 7L,
                ),
            )
        }

        assertEquals(1, OfflinePackPlanner.estimateSignatures(items))
    }

    @Test
    fun `v3 items across different epochs or gates count one signature per bucket`() {
        val epoch7 = mediaItem(
            id = "e7",
            encrypted = true,
            meta = GateMetadata.Sealed(3, "enc", "c1", "EthSepolia", "0xTokenA", "100", epoch = 7L),
        )
        val epoch8 = mediaItem(
            id = "e8",
            encrypted = true,
            meta = GateMetadata.Sealed(3, "enc", "c2", "EthSepolia", "0xTokenA", "100", epoch = 8L),
        )
        val otherToken = mediaItem(
            id = "other",
            encrypted = true,
            meta = GateMetadata.Sealed(3, "enc", "c3", "EthSepolia", "0xTokenB", "100", epoch = 7L),
        )

        assertEquals(3, OfflinePackPlanner.estimateSignatures(listOf(epoch7, epoch8, otherToken)))
    }

    @Test
    fun `v3 zero-threshold epochs collapse to effective epoch 0`() {
        // HavenAolImpl collapses epoch -> 0 whenever threshold == 0, so two items with
        // threshold "0" and different raw epochs share a single signature.
        val a = mediaItem(
            id = "a",
            encrypted = true,
            meta = GateMetadata.Sealed(3, "enc", "c1", "BaseMainnet", "0xToken", "0", epoch = 1L),
        )
        val b = mediaItem(
            id = "b",
            encrypted = true,
            meta = GateMetadata.Sealed(3, "enc", "c2", "base", "0xToken", "0", epoch = 99L),
        )

        assertEquals(1, OfflinePackPlanner.estimateSignatures(listOf(a, b)))
    }

    @Test
    fun `sealed v1 items chunk at 20 cids per batch signature`() {
        val twenty = (1..20).map { i ->
            mediaItem(
                id = "v1-$i",
                encrypted = true,
                meta = GateMetadata.Sealed(1, "enc", "cid-$i", "EthSepolia", "0xToken", "1"),
            )
        }
        val twentyOne = twenty + mediaItem(
            id = "v1-21",
            encrypted = true,
            meta = GateMetadata.Sealed(1, "enc", "cid-21", "11155111", "0xToken", " 0 "), // normalizes threshold -> "1"
        )

        assertEquals(1, OfflinePackPlanner.estimateSignatures(twenty))
        assertEquals(2, OfflinePackPlanner.estimateSignatures(twentyOne))
    }

    @Test
    fun `v4 premiere stages separate by marketCapTarget`() {
        val stage1 = mediaItem(
            id = "s1",
            encrypted = true,
            meta = GateMetadata.Sealed(
                version = 4,
                encryptedAesKey = "enc",
                chain = "ArbitrumOne",
                tokenAddress = "0xToken",
                threshold = "1",
                epoch = 1L,
                marketCapTarget = 10L,
                oracleAddress = "0xOracle",
            ),
        )
        val stage1Sibling = stage1.copy(id = "s1b")
        val stage2 = mediaItem(
            id = "s2",
            encrypted = true,
            meta = (stage1.encryptionMetadata as GateMetadata.Sealed).copy(marketCapTarget = 25L),
        )

        assertEquals(2, OfflinePackPlanner.estimateSignatures(listOf(stage1, stage1Sibling, stage2)))
    }

    @Test
    fun `fail-closed and clear items contribute zero signatures`() {
        val clear = mediaItem(id = "clear", encrypted = false, meta = null)
        val legacy = mediaItem(id = "legacy", encrypted = true, meta = GateMetadata.V1(byteArrayOf(1), "n"))
        val conflict = mediaItem(
            id = "conflict",
            encrypted = true,
            meta = GateMetadata.Sealed(
                version = 3,
                encryptedAesKey = "enc",
                chain = "EthSepolia",
                tokenAddress = "0xToken",
                threshold = "1",
                epoch = 1L,
                attributeGateType = 1L, // contradicts version 3 -> gateTypeConflict
            ),
        )
        val unknownChain = mediaItem(
            id = "bad-chain",
            encrypted = true,
            meta = GateMetadata.Sealed(1, "enc", "cid", "Solana", "0xToken", "1"),
        )

        assertEquals(
            0,
            OfflinePackPlanner.estimateSignatures(listOf(clear, legacy, conflict, unknownChain)),
        )
    }

    @Test
    fun `buildPlan excludes locked rows, skips already-held keys, and sums download sizes`() {
        val alreadyUnlocked = mediaItem(
            id = "k-ready",
            encrypted = true,
            sizeBytes = 5_000L,
            pieceCid = "bafk1",
            meta = GateMetadata.Sealed(3, "enc", "c1", "EthSepolia", "0xToken", "1", epoch = 1L),
        )
        val needsBoth = mediaItem(
            id = "needs-both",
            encrypted = true,
            sizeBytes = 15_000L,
            pieceCid = "bafk2",
            meta = GateMetadata.Sealed(3, "enc", "c2", "EthSepolia", "0xToken", "1", epoch = 2L),
        )
        val unsized = mediaItem(
            id = "unsized",
            encrypted = false,
            sizeBytes = null,
            pieceCid = "bafk3",
            meta = null,
        )
        val alreadyOnDisk = mediaItem(
            id = "on-disk",
            encrypted = false,
            sizeBytes = 99_000L,
            pieceCid = "bafk4",
            meta = null,
        )
        val locked = mediaItem(
            id = "locked",
            encrypted = true,
            feedLocked = true,
            sizeBytes = 50_000L,
            pieceCid = "bafk5",
            meta = GateMetadata.Sealed(3, "enc", "c5", "EthSepolia", "0xOther", "1", epoch = 1L),
        )

        val plan = OfflinePackPlanner.buildPlan(
            intent = OfflinePackIntent.STAGE_OFFLINE,
            selectedItems = listOf(alreadyUnlocked, needsBoth, unsized, alreadyOnDisk, locked),
            keyReadyIds = setOf("k-ready"),
            playableOnDiskIds = setOf("on-disk"),
        )

        assertEquals(listOf("k-ready", "needs-both", "unsized", "on-disk"), plan.items.map { it.id })
        assertEquals(listOf("needs-both"), plan.itemsNeedingKeys.map { it.id })
        assertEquals(listOf("k-ready", "needs-both", "unsized"), plan.itemsNeedingDownload.map { it.id })
        assertEquals(1, plan.signatureCount)
        assertEquals(20_000L, plan.knownDownloadBytes)
        assertEquals(1, plan.unknownSizeCount)
        assertFalse(plan.isAlreadySatisfied)
    }

    @Test
    fun `plan reports satisfied when keys and files are already present`() {
        val item = mediaItem(
            id = "done",
            encrypted = true,
            sizeBytes = 1024L,
            pieceCid = "bafkdone",
            meta = GateMetadata.Sealed(3, "enc", "c1", "EthSepolia", "0xToken", "1", epoch = 1L),
        )

        val unlockPlan = OfflinePackPlanner.buildPlan(
            intent = OfflinePackIntent.UNLOCK_KEYS,
            selectedItems = listOf(item),
            keyReadyIds = setOf("done"),
            playableOnDiskIds = emptySet(),
        )
        assertTrue(unlockPlan.isAlreadySatisfied)
        assertNull(unlockPlan.knownDownloadBytes)

        val stagePlan = OfflinePackPlanner.buildPlan(
            intent = OfflinePackIntent.STAGE_OFFLINE,
            selectedItems = listOf(item),
            keyReadyIds = setOf("done"),
            playableOnDiskIds = setOf("done"),
        )
        assertTrue(stagePlan.isAlreadySatisfied)
    }

    private fun mediaItem(
        id: String,
        encrypted: Boolean,
        meta: GateMetadata?,
        feedLocked: Boolean = false,
        sizeBytes: Long? = null,
        pieceCid: String? = null,
    ) = MediaItem(
        id = id,
        kind = MediaKind.AUDIO,
        owner = "0xabc",
        title = "Title $id",
        description = null,
        mimeType = "audio/mpeg",
        fileExtension = ".mp3",
        filenameHint = null,
        sizeBytes = sizeBytes,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        createdAtBlock = 100L,
        expiresAtBlock = null,
        pieceRef = pieceCid?.let {
            PieceRef(
                pieceCid = it,
                size = sizeBytes ?: 0L,
                providerServiceUrls = emptyList(),
                chain = FocChain.CALIBRATION,
            )
        },
        filecoinCid = null,
        encryptedCid = null,
        cidHash = null,
        gate = null,
        isEncrypted = encrypted,
        encryptionMetadata = meta,
        cidEncryptionMetadata = null,
        attestation = null,
        arkivStatus = ArkivStatus.FRESH,
        contentCacheStatus = ContentCacheStatus.UNCACHED,
        lastAccessedAt = null,
        feedLocked = feedLocked,
    )
}
