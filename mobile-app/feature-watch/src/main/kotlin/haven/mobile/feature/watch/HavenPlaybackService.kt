package haven.mobile.feature.watch

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.common.MediaItem
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory

/**
 * Playback that survives leaving the app.
 *
 * Audio previously stopped the moment Haven was backgrounded, because the player lived in a
 * composable — when the UI went away, so did playback. On Android the only way round that is for a
 * service to own the player, which also buys the system notification and lockscreen controls for free.
 *
 * The player is created here and handed to the UI through a `MediaController`, so there is exactly one
 * player: no risk of a screen and a service both holding one and fighting over the audio focus.
 *
 * Plays local files — the staged, already-decrypted content — and `havenfee://` streams,
 * whose bytes are range-decrypted by [FeeDataSource] from a foc seekable piece this
 * process already holds a lease on. Nothing here fetches metadata or leaves the device:
 * retrieval stays inside foc, decryption inside the registered session.
 */
@OptIn(UnstableApi::class)
class HavenPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        // FFmpeg software decoders (Vorbis etc.) as a fallback behind the
        // platform MediaCodec decoders: extension renderers ON keeps hardware
        // decoders first and only consults FFmpeg when they cannot decode.
        val renderersFactory = NextRenderersFactory(applicationContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        // Index seeking is the fallback for an MP3 with no usable seek table: a song is a seek
        // into its album's file, so "not seekable" would mean "cannot start".
        val extractors = DefaultExtractorsFactory()
            .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)

        // HLS-aware factory: DefaultMediaSourceFactory delegates .m3u8 / application/vnd.apple.mpegurl
        // to HlsMediaSource via its registry, but wire explicitly so havenfee:// playlists (whose
        // extension is absent) and explicit-mime items route correctly, all over FeeRouting.
        val dataSourceFactory: DataSource.Factory = FeeRoutingDataSourceFactory()
        val hlsFactory = HlsMediaSource.Factory(dataSourceFactory)
        val defaultFactory = DefaultMediaSourceFactory(dataSourceFactory, extractors)
        val mediaSourceFactory = object : MediaSource.Factory by defaultFactory {
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val uri = mediaItem.localConfiguration?.uri
                val isHls = mediaItem.localConfiguration?.mimeType == "application/vnd.apple.mpegurl" ||
                    uri?.path?.substringBefore('?')?.endsWith(".m3u8") == true
                return if (isHls) hlsFactory.createMediaSource(mediaItem) else defaultFactory.createMediaSource(mediaItem)
            }
            override fun getSupportedTypes(): IntArray = defaultFactory.getSupportedTypes()
        }
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setRenderersFactory(renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // Handle audio focus: pause for a phone call, resume after. Doing this manually is
                // the usual source of "why is my music still playing under the call".
                /* handleAudioFocus = */ true,
            )
            // A talk or a set is long-form; pausing on an unplugged headset is what a listener expects.
            .setHandleAudioBecomingNoisy(true)
            // The next track is fetched while this one plays, possibly with the lid closed.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        mediaSession = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /**
     * Nothing is playing and the app is gone: stop, rather than leaving an idle foreground service and
     * a stale notification behind.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }
}
