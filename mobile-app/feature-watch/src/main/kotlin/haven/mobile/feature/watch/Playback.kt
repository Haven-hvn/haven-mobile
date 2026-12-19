package haven.mobile.feature.watch

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One shared player-error surface. The service-side player can fail (dead
 * streaming session, corrupt chunk, unsupported container) while the UI's
 * [ContentState] still says Ready/Streaming; without a channel back, that
 * failure rendered as a silent black screen. [WatchViewModel] collects this
 * and converts the open item to a retryable Failed state.
 */
/**
 * Media3 player errors arrive as platform text (codec names, source URLs,
 * stable code names). The reader gets a sentence and a next step; the raw
 * code name is for logs/diagnostics, not for the error screen.
 */
internal fun playerErrorMessage(errorCodeName: String?): String {
    val name = errorCodeName.orEmpty()
    return when {
        "DECODER" in name || "PARSING" in name || "FORMAT" in name ->
            "This device couldn't play this file's format. Try again, or open it on another device."
        "NETWORK" in name || "_IO_" in name ->
            "The connection dropped while playing. Try again when you have signal."
        else -> "The player hit a problem with this item. Tap Try again."
    }
}

object PlaybackErrorBus {
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    fun report(message: String) { _error.value = message }
    fun clear() { _error.value = null }
}

/**
 * Playback plumbing, kept out of the screen.
 *
 * Two mechanisms live here because both are lifecycle-bound and easy to get subtly wrong: connecting
 * to the playback service, and entering picture-in-picture.
 */

/**
 * Connects to [HavenPlaybackService] and queues [file], returning the controller once it is ready.
 *
 * A `MediaController` *is* a `Player`, so `PlayerView` accepts it directly — the UI does not care that
 * the actual player lives in a service. Released on dispose; the service keeps playing if the user
 * left with something playing, which is the entire point.
 *
 * [queue] is the session's play queue, when there is one. It is used only to decide whether the
 * player is *already* playing something that belongs to this item: a global shuffle may currently
 * sit on a track from a different album file, so comparing against the single [file] alone would
 * wrongly conclude "different item" and reset a playing shuffle to its start on a re-expand.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun rememberPlaybackController(
    file: File? = null,
    queue: List<QueueTrack> = emptyList(),
    streamUri: android.net.Uri? = null,
    playbackSpeed: Float = 1f,
    mediaId: String? = null,
    mediaTitle: String? = null,
    albumTitle: String? = null,
    artist: String? = null,
    artworkFile: File? = null,
): State<MediaController?> {
    val context = LocalContext.current
    val itemUri = streamUri ?: android.net.Uri.fromFile(checkNotNull(file) { "file or streamUri required" })
    val identity = itemUri.toString()

    val controllerState = produceState<MediaController?>(initialValue = null, identity) {
        val token = SessionToken(context, ComponentName(context, HavenPlaybackService::class.java))
        // Retry the service connection instead of swallowing the first failure
        // to a permanent null (infinite spinner): service starts can race.
        var controller: MediaController? = null
        var attempt = 0
        while (controller == null && attempt < 3 && isActive) {
            controller = runCatching {
                MediaController.Builder(context, token).buildAsync().await()
            }.getOrNull()
            if (controller == null && ++attempt < 3) delay(500L * attempt)
        }
        if (controller == null) {
            PlaybackErrorBus.report("The player service couldn't start. Tap Try again.")
        }

        if (controller != null) {
            controller.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    PlaybackErrorBus.report(playerErrorMessage(error.errorCodeName))
                }
            })
            // The service owns the player, so re-expanding the viewer reconnects to the same
            // playlist and position. Only load the file when the player is not already playing
            // something from this item — re-setting unconditionally would restart from zero on
            // every expand. The desired paths cover the whole queue (global shuffle spans albums),
            // not just the single file this screen was opened for.
            val desiredPaths = (queue.map { it.filePath }.takeIf { it.isNotEmpty() }
                ?: listOf(itemUri.path ?: identity)).toSet()
            val currentPath = controller.currentMediaItem?.localConfiguration?.uri?.path
            val alreadyPlayingThisItem = controller.mediaItemCount > 0 && currentPath in desiredPaths
            if (!alreadyPlayingThisItem) {
                val item = ExoMediaItem.Builder()
                    .setUri(itemUri)
                    .setMediaId(mediaId ?: identity)
                    .setMediaMetadata(
                        buildTrackMediaMetadata(
                            title = mediaTitle,
                            albumTitle = albumTitle ?: mediaTitle,
                            artist = artist,
                            trackNumber = null,
                            artworkFile = artworkFile,
                        ),
                    )
                    .build()
                controller.setMediaItem(item)
                controller.prepare()
                controller.playWhenReady = true
            }
        }
        value = controller

        awaitDispose {
            // Release the *connection*, not the player: the service owns that, and tearing it down
            // here would kill background playback the moment the screen rotated.
            controller?.release()
        }
    }

    // Speed is player-global in the service: applying it here (once per
    // surface that passes the session value) keeps every viewer in step,
    // including changes made from another screen while reconnected.
    LaunchedEffect(controllerState.value, playbackSpeed) {
        controllerState.value?.setPlaybackSpeed(playbackSpeed)
    }
    return controllerState
}

/** Builds Media3 [MediaMetadata] with optional title, album, artist, track number, and local artwork URI. */
internal fun buildTrackMediaMetadata(
    title: String?,
    albumTitle: String? = null,
    artist: String? = null,
    trackNumber: Int? = null,
    artworkFile: File? = null,
): MediaMetadata = MediaMetadata.Builder()
    .apply {
        title?.takeIf { it.isNotBlank() }?.let(::setTitle)
        albumTitle?.takeIf { it.isNotBlank() }?.let(::setAlbumTitle)
        artist?.takeIf { it.isNotBlank() }?.let(::setArtist)
        trackNumber?.takeIf { it > 0 }?.let(::setTrackNumber)
        if (artworkFile != null && artworkFile.exists() && artworkFile.length() > 0L) {
            setArtworkUri(android.net.Uri.fromFile(artworkFile))
        }
    }
    .build()

/**
 * Returns true when [player]'s current media item belongs to [itemId].
 * Matches explicit `mediaId` (`<itemId>` or `<itemId>#<chapterIndex>`) so
 * fallback artwork persistence can never write track A's cover into track B's slot.
 */
internal fun playerMatchesItem(player: Player, itemId: String): Boolean {
    val id = player.currentMediaItem?.mediaId.orEmpty()
    if (id.isEmpty()) return false
    return id == itemId || id.startsWith("$itemId#")
}

/**
 * Active [MediaMetadata] from [player] as Compose state, refreshed on both
 * metadata updates and item transitions so track titles, artist, and artwork stay current.
 */
@Composable
internal fun rememberPlayerMediaMetadata(player: Player?): MediaMetadata? {
    var meta by remember(player) { mutableStateOf(player?.mediaMetadata) }
    DisposableEffect(player) {
        if (player == null) {
            return@DisposableEffect onDispose {}
        }
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                meta = mediaMetadata
            }

            override fun onMediaItemTransition(mediaItem: ExoMediaItem?, reason: Int) {
                meta = player.mediaMetadata
            }
        }
        player.addListener(listener)
        meta = player.mediaMetadata
        onDispose { player.removeListener(listener) }
    }
    return meta
}

/** Clipped media items for a chapter queue: Media3 handles track ends and next/previous. */
internal fun queueMediaItems(
    queue: List<QueueTrack>,
    artworkFileForId: ((String) -> File?)? = null,
): List<ExoMediaItem> = queue.map { track ->
    val artwork = artworkFileForId?.invoke(track.albumId)
    ExoMediaItem.Builder()
        .setMediaId("${track.albumId}#${track.chapterIndex}")
        .setUri(android.net.Uri.fromFile(File(track.filePath)))
        .setMediaMetadata(
            buildTrackMediaMetadata(
                title = track.title,
                albumTitle = track.album ?: track.albumTitle,
                artist = track.artist,
                trackNumber = track.trackNumber ?: track.chapterIndex.takeIf { it >= 0 }?.plus(1),
                artworkFile = artwork,
            ),
        )
        .setClippingConfiguration(
            androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(track.startMs)
                .apply { track.endMs?.let { setEndPositionMs(it) } }
                .build(),
        )
        .build()
}

/**
 * Identity of a play queue: each track's file path plus its clip start. Two queues are the same
 * playback session when these line up in order — a shuffle reorder changes the sequence, and a
 * different album changes the paths. Kept as plain data (no [android.net.Uri]) so the comparison
 * is unit-testable on the JVM without Robolectric.
 */
fun queueFingerprint(queue: List<QueueTrack>): List<Pair<String, Long>> =
    queue.map { it.filePath to it.startMs }

/**
 * Pure answer to "has this queue already been applied to the player?" [timeline] is the player's
 * current timeline reduced to the same (path, clip start) shape. A match means we are reconnecting
 * to an existing session — re-running `setMediaItems` + `prepare()` there would reset the whole
 * album to track one, which is exactly the collapse/expand bug this guards against.
 */
fun queueAlreadyLoaded(timeline: List<Pair<String, Long>>, queue: List<QueueTrack>): Boolean =
    timeline == queueFingerprint(queue)

/** Where playback resumes inside a newly installed [queue]: item index plus offset within its clip. */
data class QueueResumeTarget(val index: Int, val positionMs: Long)

/**
 * Maps an absolute position in the playing item to the chapter track that
 * contains it in [queue], or null when [queue] is for different content.
 *
 * The playing item may be a single whole file or a `havenfee://` stream
 * (neither timeline path matches the queue's staged file), so ownership is
 * proved by media id first (`<albumId>` or `<albumId>#<chapterIndex>`, as set
 * by [rememberPlaybackController] and [queueMediaItems]) and by file path
 * second. With neither proof the queue is different content and must start
 * from its beginning, so this returns null.
 */
fun queueResumeTarget(
    queue: List<QueueTrack>,
    currentMediaId: String?,
    currentFilePath: String?,
    absolutePositionMs: Long,
): QueueResumeTarget? {
    if (queue.isEmpty()) return null
    val position = absolutePositionMs.coerceAtLeast(0L)
    val mediaAlbum = currentMediaId?.substringBefore('#')?.takeIf { it.isNotBlank() }
    val byAlbum = queue.withIndex().filter { it.value.albumId == mediaAlbum }
    val byFile = queue.withIndex().filter {
        !currentFilePath.isNullOrBlank() && it.value.filePath == currentFilePath
    }
    val candidates = when {
        byAlbum.isNotEmpty() -> byAlbum
        byFile.isNotEmpty() -> byFile
        else -> return null
    }
    val containing = candidates.firstOrNull { (_, track) ->
        position >= track.startMs && (track.endMs == null || position < track.endMs)
    }
    if (containing != null) {
        return QueueResumeTarget(containing.index, position - containing.value.startMs)
    }
    val first = candidates.minByOrNull { it.value.startMs } ?: return null
    if (position < first.value.startMs) return QueueResumeTarget(first.index, 0L)
    val last = candidates.maxByOrNull { it.value.startMs } ?: return null
    val offset = position - last.value.startMs
    val clamped = last.value.endMs?.let { end ->
        offset.coerceAtMost((end - last.value.startMs - 1L).coerceAtLeast(0L))
    } ?: offset
    return QueueResumeTarget(last.index, clamped)
}

/**
 * Apply [queue] to the service player only when its timeline does not already match it. On a cold
 * start the player holds a single whole-file item, so the fingerprint differs and the clipped queue
 * is installed. On a reconnect (mini bar expand) the player still holds the same clipped queue, so
 * this is a no-op and the current track and position survive untouched. An explicit shuffle change
 * produces a different fingerprint and is applied, as intended.
 *
 * Installing a queue must not restart playback from 0:00. That was the bug
 * when a streaming album's chapters materialised in the background
 * (the post-stream materialisation in WatchViewModel): the track list arrived,
 * this swapped the playing stream for the staged file's clipped queue, and
 * `setMediaItems` + `prepare()` reset the playhead. When the queue is the
 * playing item's own (see [queueResumeTarget]), resume at the same absolute
 * position and keep the prior play/pause intent; a queue for different
 * content still starts from its beginning.
 */
@OptIn(UnstableApi::class)
internal fun ensurePlayQueue(
    controller: MediaController,
    queue: List<QueueTrack>,
    artworkFileForId: ((String) -> File?)? = null,
) {
    if (queue.isEmpty()) return
    val timeline = (0 until controller.mediaItemCount).map { i ->
        val item = controller.getMediaItemAt(i)
        (item.localConfiguration?.uri?.path.orEmpty()) to item.clippingConfiguration.startPositionMs
    }
    if (queueAlreadyLoaded(timeline, queue)) return
    val items = queueMediaItems(queue, artworkFileForId)
    val currentIndex = controller.currentMediaItemIndex
    // Clipped items report a clip-relative position; adding the clip's start
    // gives the absolute position in the underlying file. Unclipped whole
    // files and streams have a 0 clip start, so this is their position as-is.
    val absolutePositionMs = timeline.getOrNull(currentIndex)?.second?.plus(
        controller.currentPosition.coerceAtLeast(0L),
    ) ?: controller.currentPosition.coerceAtLeast(0L)
    val resume = queueResumeTarget(
        queue = queue,
        currentMediaId = controller.currentMediaItem?.mediaId,
        currentFilePath = timeline.getOrNull(currentIndex)?.first,
        absolutePositionMs = absolutePositionMs,
    )
    val wasPlayWhenReady = controller.playWhenReady
    if (resume != null) {
        controller.setMediaItems(items, resume.index, resume.positionMs)
    } else {
        controller.setMediaItems(items)
    }
    controller.prepare()
    controller.playWhenReady = wasPlayWhenReady
}

/**
 * `ListenableFuture` -> suspend, without pulling in kotlinx-coroutines-guava for one call.
 *
 * The direct executor is deliberate: the continuation resumes on whichever thread completed the
 * future, and `produceState` is already inside a coroutine that hops back for the state write.
 */
private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addListener(
        {
            runCatching { get() }.fold(
                onSuccess = { continuation.resume(it) },
                onFailure = { continuation.resumeWithException(it) },
            )
        },
        Executor { command -> command.run() },
    )
    continuation.invokeOnCancellation { cancel(false) }
}

/**
 * Keeps video playing in a floating window when the user leaves.
 *
 * Two paths, because the good one is API 31+:
 *  - 31 and above set `autoEnterEnabled`, and the system handles the transition seamlessly — no
 *    listener, no timing to get wrong, and it animates properly.
 *  - below that, the app has to ask on the way out, which is what `onUserLeaveHint` is for.
 *
 * Both are torn down on dispose so a paused or finished video does not follow the user out of the app.
 */
@Composable
internal fun EnablePictureInPicture(player: Player?, enabled: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    if (activity == null || !enabled) return

    DisposableEffect(activity, player) {
        val params = PictureInPictureParams.Builder()
            // 16:9 matches the viewer's own aspect. A wrong ratio here letterboxes the PiP window.
            .setAspectRatio(Rational(16, 9))
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setAutoEnterEnabled(true)
                }
            }
            .build()

        runCatching { activity.setPictureInPictureParams(params) }

        val leaveHint = Runnable {
            // Only take over the screen if something is actually playing.
            val playing = player?.isPlaying == true
            if (playing && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                runCatching { activity.enterPictureInPictureMode(params) }
            }
        }
        activity.addOnUserLeaveHintListener(leaveHint)

        onDispose {
            activity.removeOnUserLeaveHintListener(leaveHint)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    activity.setPictureInPictureParams(
                        PictureInPictureParams.Builder().setAutoEnterEnabled(false).build(),
                    )
                }
            }
        }
    }
}

/**
 * Stops whatever the playback service is playing and empties it. Used on identity switch:
 * the service player would otherwise keep playing the previous identity's staged plaintext.
 */
@OptIn(UnstableApi::class)
suspend fun stopServicePlayback(context: Context) {
    runCatching {
        val token = SessionToken(context, ComponentName(context, HavenPlaybackService::class.java))
        val controller = MediaController.Builder(context, token).buildAsync().await()
        try {
            controller.stop()
            controller.clearMediaItems()
        } finally {
            controller.release()
        }
    }
}

/**
 * Fades the service player down and pauses it - the sleep timer's expiry
 * action. Unlike [stopServicePlayback] (identity switch: the queue belongs
 * to the previous wallet), resume after a sleep pause is a plain play on the
 * intact queue. Volume is restored before releasing so a morning resume
 * starts at normal level even if the fade was cut short. Best-effort like
 * its siblings.
 */
@OptIn(UnstableApi::class)
suspend fun fadeOutAndPauseServicePlayback(context: Context, fadeMs: Long = 10_000L) {
    runCatching {
        val token = SessionToken(context, ComponentName(context, HavenPlaybackService::class.java))
        val controller = MediaController.Builder(context, token).buildAsync().await()
        try {
            val steps = 10
            for (step in 1..steps) {
                controller.setVolume(1f - step.toFloat() / steps)
                delay(fadeMs / steps)
            }
            controller.pause()
        } finally {
            runCatching { controller.setVolume(1f) }
            controller.release()
        }
    }
}

/**
 * Connects to [HavenPlaybackService] without queuing anything, for UI that observes or steers
 * playback from outside the viewer — the shell's mini bar. Multiple controllers on one session
 * are cheap; each is just a connection, released on dispose.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun rememberServiceController(): State<MediaController?> {
    val context = LocalContext.current

    return produceState<MediaController?>(initialValue = null) {
        val token = SessionToken(context, ComponentName(context, HavenPlaybackService::class.java))
        val controller = runCatching {
            MediaController.Builder(context, token).buildAsync().await()
        }.getOrNull()
        value = controller

        awaitDispose {
            controller?.release()
        }
    }
}

/**
 * Play state as Compose state, so a play/pause button recomposes when playback changes from
 * anywhere — the viewer, the mini bar, the notification, the lockscreen.
 */
@Composable
internal fun rememberIsPlaying(player: Player?): Boolean {
    var isPlaying by remember(player) { mutableStateOf(player?.isPlaying == true) }

    DisposableEffect(player) {
        if (player == null) {
            return@DisposableEffect onDispose {}
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPlaying = player.isPlaying
            }
        }
        player.addListener(listener)
        isPlaying = player.isPlaying
        onDispose { player.removeListener(listener) }
    }

    return isPlaying
}

/**
 * Position snapshot for the mini player, in the spirit of AntennaPod's collapsed player: the bar
 * shows a thin progress edge rather than a seekbar, so it needs position/duration but never
 * seeks from here — tapping expands the full viewer for that.
 *
 * Media3 pushes state changes but not a position tick, so the snapshot refreshes on every
 * player event plus a half-second poll while something is playing. Stale reads are harmless:
 * the worst case is a progress edge a beat behind.
 */
data class PlaybackProgress(
    val positionMs: Long,
    val durationMs: Long,
    val isBuffering: Boolean,
)

@Composable
internal fun rememberPlaybackProgress(player: Player?): PlaybackProgress {
    var progress by remember(player) {
        mutableStateOf(PlaybackProgress(positionMs = 0L, durationMs = 0L, isBuffering = false))
    }

    DisposableEffect(player) {
        if (player == null) {
            return@DisposableEffect onDispose {}
        }
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                progress = p.readProgress()
            }
        }
        player.addListener(listener)
        progress = player.readProgress()
        onDispose { player.removeListener(listener) }
    }

    val playing = rememberIsPlaying(player)
    LaunchedEffect(player, playing) {
        // Poll only while playing; a paused bar is static, so there is nothing to refresh.
        // Each write to `progress` recomposes on its own — no extra tick state needed.
        while (isActive && playing && player != null) {
            delay(PROGRESS_POLL_MS)
            progress = player.readProgress()
        }
    }

    return progress
}

private fun Player.readProgress(): PlaybackProgress {
    val position = currentPosition.coerceAtLeast(0L)
    val duration = duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
    return PlaybackProgress(
        positionMs = position,
        durationMs = duration,
        isBuffering = playbackState == Player.STATE_BUFFERING,
    )
}

/**
 * Fraction for the progress edge, 0..1. Unknown or zero duration yields 0 rather than NaN —
 * the bar renders empty instead of flashing full.
 */
fun progressFraction(positionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L || positionMs <= 0L) return 0f
    return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

/**
 * Compact clock label (`m:ss`, or `h:mm:ss` past the hour). Unknown/negative time renders as
 * `--:--` so the bar never shows a bogus `0:00` for a stream with no duration yet.
 */
fun formatPlaybackTime(ms: Long): String {
    if (ms < 0L) return "--:--"
    val totalSeconds = ms / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

private const val PROGRESS_POLL_MS = 500L

/**
 * Drag-to-dismiss settle decision for the viewer.
 *
 * Release past [thresholdPx] collapses; so does a fast downward fling even from a short drag
 * (velocity is in px/s, positive downward). Anything else — short slow drags, upward flings,
 * zero offset — springs back. Pure so the gesture math stays unit-tested without a device.
 */
fun shouldCollapseOnRelease(offsetPx: Float, thresholdPx: Float, velocityPxPerSec: Float): Boolean {
    if (offsetPx <= 0f) return false
    return offsetPx >= thresholdPx || velocityPxPerSec >= GESTURE_FLING_PX_PER_SEC
}

/**
 * Swipe-up-to-expand settle decision for the mini bar: the mirror of
 * [shouldCollapseOnRelease]. Release past [thresholdPx] upward expands; so does a fast
 * upward fling from a short drag. Downward motion means nothing here — the bar has no
 * dismiss — so it always springs back. Pure so the gesture math stays unit-tested.
 */
fun shouldExpandOnRelease(offsetPx: Float, thresholdPx: Float, velocityPxPerSec: Float): Boolean {
    if (offsetPx >= 0f) return false
    return -offsetPx >= thresholdPx || velocityPxPerSec <= -GESTURE_FLING_PX_PER_SEC
}

private const val GESTURE_FLING_PX_PER_SEC = 1_800f

/** Compose gives a `Context`, PiP needs the `Activity` behind it. */
private tailrec fun Context.findActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
