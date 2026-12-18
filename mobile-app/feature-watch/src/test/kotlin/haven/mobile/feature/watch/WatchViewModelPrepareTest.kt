package haven.mobile.feature.watch

import android.content.Context
import cloud.filecoin.foc.cache.PieceRef
import haven.mobile.core.attestation.AttestationVerifier
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PlaintextSpool
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.FollowStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.collections.GateAccessChecker
import haven.mobile.core.collections.gateKeyOrNull
import haven.mobile.core.crypto.AesKeyCache
import haven.mobile.core.crypto.HavenCipher
import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.TokenGate
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.wallet.WalletSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchViewModelPrepareTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `prepare stops at NeedsSignature when gateHeld is true without signing or reconnecting`() =
        runTest(testDispatcher) {
            val media = encryptedMedia(MediaKind.VIDEO)
            val env = buildEnv(media, gateHeld = true)

            val content = prepareAndReadContent(env, media)

            assertEquals(ContentState.NeedsSignature(gateHeld = true), content)
            coVerify(exactly = 0) { env.havenAol.decrypt(any(), any()) }
            coVerify(exactly = 0) { env.walletSession.reconnect() }
            coVerify(exactly = 0) { env.walletSession.signTypedDataV4(any(), any()) }
        }

    @Test
    fun `prepare stops at NeedsSignature when gateHeld is null without signing or reconnecting`() =
        runTest(testDispatcher) {
            val media = encryptedMedia(MediaKind.VIDEO)
            val env = buildEnv(media, gateHeld = null)

            val content = prepareAndReadContent(env, media)

            assertEquals(ContentState.NeedsSignature(gateHeld = null), content)
            coVerify(exactly = 0) { env.havenAol.decrypt(any(), any()) }
            coVerify(exactly = 0) { env.walletSession.reconnect() }
            coVerify(exactly = 0) { env.walletSession.signTypedDataV4(any(), any()) }
        }

    @Test
    fun `prepare stops at NeedsSignature when gateHeld is false without signing or reconnecting`() =
        runTest(testDispatcher) {
            val media = encryptedMedia(MediaKind.AUDIO)
            val env = buildEnv(media, gateHeld = false)

            val content = prepareAndReadContent(env, media)

            assertEquals(ContentState.NeedsSignature(gateHeld = false), content)
            coVerify(exactly = 0) { env.havenAol.decrypt(any(), any()) }
            coVerify(exactly = 0) { env.walletSession.reconnect() }
            coVerify(exactly = 0) { env.walletSession.signTypedDataV4(any(), any()) }
        }

    private suspend fun TestScope.prepareAndReadContent(
        env: TestEnv,
        media: MediaItem,
    ): ContentState? {
        val collector = backgroundScope.launch {
            env.viewModel.uiState.collect {}
        }
        env.viewModel.open(media.id)
        advanceUntilIdle()
        env.viewModel.prepare(media)
        advanceUntilIdle()
        val state = (env.viewModel.uiState.value as? WatchUiState.Ready)?.content
        collector.cancel()
        return state
    }

    private fun buildEnv(media: MediaItem, gateHeld: Boolean?): TestEnv {
        val gate = requireNotNull(media.gate)
        val gateKey = requireNotNull(gate.gateKeyOrNull())
        val havenAol = mockk<HavenAol>(relaxed = true) {
            coEvery { precheck(any()) } returns null
            coEvery { hasCachedKey(any()) } returns false
        }
        val havenCache = mockk<HavenCache>(relaxed = true) {
            coEvery { isAvailable(any()) } returns true
            coEvery { storesUnlocked() } returns false
        }
        val plaintextSpool = mockk<PlaintextSpool>(relaxed = true) {
            coEvery { find(any(), any()) } returns null
        }
        val aesKeyCache = mockk<AesKeyCache>(relaxed = true) {
            coEvery { getSuspend(any()) } returns null
        }
        val mediaRepository = mockk<MediaRepository>(relaxed = true) {
            every { observeItem(media.id) } returns flowOf(media)
            every { observeComments(media.id) } returns flowOf(emptyList())
            coEvery { refreshItem(media.id) } returns Result.success(Unit)
        }
        val favouritesStore = mockk<FavouritesStore>(relaxed = true) {
            every { favouriteIds } returns MutableStateFlow(emptySet())
        }
        val followStore = mockk<FollowStore>(relaxed = true) {
            every { followedOwners } returns MutableStateFlow(emptySet())
        }
        val gateAccessChecker = mockk<GateAccessChecker>(relaxed = true) {
            coEvery { verdicts(any(), any(), any()) } returns
                if (gateHeld == null) emptyMap() else mapOf(gateKey to gateHeld)
        }
        val settingsRepository = mockk<SettingsRepository>(relaxed = true) {
            every { enabledChains } returns MutableStateFlow(emptySet())
        }
        val feedPreparationManager = mockk<FeedPreparationManager>(relaxed = true) {
            every { preparationFor(any()) } returns null
        }
        val walletSession = mockk<WalletSession>(relaxed = true) {
            every { address } returns MutableStateFlow(WALLET_ADDRESS)
            every { isLive } returns MutableStateFlow(true)
        }
        val playbackSession = mockk<PlaybackSession>(relaxed = true) {
            every { stateFor(any()) } returns PlaybackSession.State(itemId = media.id)
        }
        val appContext = mockk<Context>(relaxed = true)
        val viewModel = WatchViewModel(
            havenAol = havenAol,
            havenCache = havenCache,
            unlockedStore = mockk<UnlockedStore>(relaxed = true),
            havenCipher = mockk<HavenCipher>(relaxed = true),
            plaintextSpool = plaintextSpool,
            aesKeyCache = aesKeyCache,
            mediaRepository = mediaRepository,
            favouritesStore = favouritesStore,
            followStore = followStore,
            attestationVerifier = mockk<AttestationVerifier>(relaxed = true),
            seenStore = mockk<SeenStore>(relaxed = true),
            gateAccessChecker = gateAccessChecker,
            settingsRepository = settingsRepository,
            nowPlaying = mockk<NowPlayingRepository>(relaxed = true),
            playbackSession = playbackSession,
            feedPreparationManager = feedPreparationManager,
            walletSession = walletSession,
            appContext = appContext,
        )
        return TestEnv(viewModel, havenAol, walletSession)
    }

    private fun encryptedMedia(kind: MediaKind) = MediaItem(
        id = "item-encrypted-1",
        kind = kind,
        owner = WALLET_ADDRESS,
        title = "Encrypted Test Item",
        description = null,
        mimeType = if (kind == MediaKind.AUDIO) "audio/mpeg" else "video/mp4",
        fileExtension = if (kind == MediaKind.AUDIO) "mp3" else "mp4",
        filenameHint = null,
        sizeBytes = 1024L,
        createdAt = Instant.fromEpochSeconds(1_700_000_000L),
        createdAtBlock = null,
        expiresAtBlock = null,
        pieceRef = PieceRef(
            pieceCid = "baga6ea4seaqtestpiece",
            size = 1024L,
            providerServiceUrls = emptyList(),
        ),
        filecoinCid = null,
        encryptedCid = null,
        cidHash = null,
        gate = TokenGate(
            chain = "arbitrum",
            tokenAddress = "0x1111111111111111111111111111111111111111",
            threshold = 1.0,
        ),
        isEncrypted = true,
        encryptionMetadata = null,
        cidEncryptionMetadata = null,
        attestation = null,
        arkivStatus = ArkivStatus.FRESH,
        contentCacheStatus = ContentCacheStatus.CACHED,
        lastAccessedAt = null,
    )

    private data class TestEnv(
        val viewModel: WatchViewModel,
        val havenAol: HavenAol,
        val walletSession: WalletSession,
    )

    private companion object {
        const val WALLET_ADDRESS = "0x2222222222222222222222222222222222222222"
    }
}
