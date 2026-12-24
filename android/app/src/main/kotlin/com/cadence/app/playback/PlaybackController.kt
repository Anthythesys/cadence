package com.cadence.app.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Client-side [MediaController] binder for [CadencePlayerService], exposed to Compose
 * through snapshot state so the UI recomposes when playback state changes.
 *
 * - [connect] builds the controller async and wires state listeners; [disconnect] releases it.
 * - Transport helpers ([play]/[pause]/[next]/[previous]/[seekTo]) are no-ops while disconnected.
 * - A 500 ms ticker keeps [currentPositionMs] fresh while a controller is connected, so
 *   seek bars animate without extra work in the UI.
 * - The sleep timer is a main-thread [Handler] posted delay that pauses the controller.
 */
class PlaybackController {

    // ---- Observable snapshot state (Compose reads these; they recompose on change). ----
    private val _connected = mutableStateOf(false)
    private val _isPlaying = mutableStateOf(false)
    private val _currentTitle = mutableStateOf<String?>(null)
    private val _currentArtist = mutableStateOf<String?>(null)
    private val _currentArtworkUri = mutableStateOf<String?>(null)
    private val _currentPlaylist = mutableStateOf<String?>(null)
    private val _currentMediaId = mutableStateOf<String?>(null)
    private val _currentMediaUri = mutableStateOf<Uri?>(null)
    private val _currentPositionMs = mutableLongStateOf(0L)
    private val _durationMs = mutableLongStateOf(0L)
    private val _sleepTimerRemainingMs = mutableLongStateOf(0L)
    private val _shuffleEnabled = mutableStateOf(false)
    private val _repeatMode = mutableStateOf(Player.REPEAT_MODE_OFF)

    val connected: Boolean get() = _connected.value
    val isPlaying: Boolean get() = _isPlaying.value
    val currentTitle: String? get() = _currentTitle.value
    val currentArtist: String? get() = _currentArtist.value
    val currentArtworkUri: String? get() = _currentArtworkUri.value
    /** Playlist this track was played from, carried in MediaMetadata.albumTitle. */
    val currentPlaylist: String? get() = _currentPlaylist.value

    /** Media id of the playing item, so the UI can key per-track state (e.g. likes). */
    val currentMediaId: String? get() = _currentMediaId.value

    /** Local-content URI of the playing item, so the UI can derive a file for audio classification. */
    val currentMediaUri: Uri? get() = _currentMediaUri.value

    val currentPositionMs: Long get() = _currentPositionMs.value
    val durationMs: Long get() = _durationMs.value
    val sleepTimerRemainingMs: Long get() = _sleepTimerRemainingMs.value
    val shuffleEnabled: Boolean get() = _shuffleEnabled.value
    val repeatMode: Int get() = _repeatMode.value

    var controller: MediaController? = null
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            controller?.let { c ->
                _currentPositionMs.value = c.currentPosition.coerceAtLeast(0L)
                _durationMs.value = c.duration.coerceAtLeast(0L)
            }
            // Update sleep timer countdown while armed
            if (sleepTimerEndsAtMs > 0L) {
                _sleepTimerRemainingMs.value = sleepTimerRemainingMsValue()
            }
            mainHandler.postDelayed(this, TICKER_INTERVAL_MS)
        }
    }

    private var sleepTimerRunnable: Runnable? = null
    private var sleepTimerEndsAtMs: Long = 0L

    /**
     * Binds the [MediaController] to [CadencePlayerService]. Safe to call repeatedly: it
     * releases any previous controller first.
     */
    fun connect(context: Context) {
        disconnect()
        val token = SessionToken(context, ComponentName(context, CadencePlayerService::class.java))
        val future: ListenableFuture<MediaController> =
            MediaController.Builder(context, token)
                .setListener(mediaControllerListener)
                .buildAsync()
        Futures.addCallback(future, object : com.google.common.util.concurrent.FutureCallback<MediaController> {
            override fun onSuccess(controller: MediaController) {
                controller.addListener(playerListener)
                this@PlaybackController.controller = controller
                _connected.value = true
                mainHandler.post(ticker)
                syncFrom(controller)
            }

            override fun onFailure(t: Throwable) {
                _connected.value = false
            }
        }, java.util.concurrent.Executor { mainHandler.post(it) })
    }

    fun disconnect() {
        cancelSleepTimer()
        mainHandler.removeCallbacks(ticker)
        controller?.let { c ->
            c.removeListener(playerListener)
            c.release()
        }
        controller = null
        _connected.value = false
        _isPlaying.value = false
    }

    // ---- transport (no-ops when disconnected) ----
    fun play() { controller?.play() }
    fun pause() { controller?.pause() }
    fun next() { controller?.seekToNextMediaItem() }
    /**
     * Restarts the current track when playback is more than [PREVIOUS_RESTART_THRESHOLD_MS]
     * into it; otherwise steps back to the previous media item (the usual "previous track"
     * gesture). Media3's own player only does the latter, hence the explicit branch.
     */
    fun previous() {
        mainHandler.post {
            val c = controller ?: return@post
            val position = c.currentPosition
            if (position != androidx.media3.common.C.TIME_UNSET && position > PREVIOUS_RESTART_THRESHOLD_MS) {
                c.seekTo(0L)
            } else {
                c.seekToPreviousMediaItem()
            }
        }
    }
    fun seekTo(ms: Long) { controller?.seekTo(ms) }
    // MediaController must be touched on the main thread; the same null-safe
    // `controller?.` pattern as the other transport helpers, via mainHandler.
    fun setShuffle(enabled: Boolean) {
        mainHandler.post { controller?.setShuffleModeEnabled(enabled) }
    }

    /** Cycles OFF -> ALL -> ONE -> OFF, mirroring the player's own repeat mode. */
    fun cycleRepeatMode() {
        mainHandler.post {
            val next = when (_repeatMode.value) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            controller?.repeatMode = next
        }
    }

    /**
     * [minutes] == 0 cancels; otherwise pauses playback [minutes] minutes from now.
     * [sleepTimerRemainingMs] is kept fresh by the same ticker while the timer runs.
     */
    fun setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        if (minutes <= 0) return
        sleepTimerEndsAtMs = System.currentTimeMillis() + minutes * 60_000L
        _sleepTimerRemainingMs.value = sleepTimerRemainingMsValue()
        sleepTimerRunnable = Runnable {
            controller?.pause()
            sleepTimerEndsAtMs = 0L
            _sleepTimerRemainingMs.value = 0L
            sleepTimerRunnable = null
        }
        mainHandler.postDelayed(sleepTimerRunnable!!, minutes * 60_000L)
    }

    fun cancelSleepTimer() {
        sleepTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepTimerRunnable = null
        sleepTimerEndsAtMs = 0L
        _sleepTimerRemainingMs.value = 0L
    }

    private fun sleepTimerRemainingMsValue(): Long =
        (sleepTimerEndsAtMs - System.currentTimeMillis()).coerceAtLeast(0L)

    // ---- listeners ----
    private val mediaControllerListener = object : MediaController.Listener {
        override fun onDisconnected(c: MediaController) {
            _connected.value = false
            _isPlaying.value = false
        }

        override fun onError(c: MediaController, e: androidx.media3.session.SessionError) {
            _isPlaying.value = false
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _currentMediaId.value = mediaItem?.mediaId ?: controller?.currentMediaItem?.mediaId
            _currentMediaUri.value = controller?.currentMediaItem?.localConfiguration?.uri
            controller?.let { syncFrom(it) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
        }

        // Mirror shuffle/repeat so the UI follows the player even when it was
        // changed elsewhere (service restore, notification controls, ...).
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _shuffleEnabled.value = shuffleModeEnabled
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _repeatMode.value = repeatMode
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val c = controller ?: return
            _durationMs.value = c.duration.coerceAtLeast(0L)
            if (playbackState == Player.STATE_ENDED) _currentPositionMs.value = 0L
        }
    }

    private fun syncFrom(c: MediaController) {
        val item = c.currentMediaItem
        _currentMediaId.value = item?.mediaId
        _currentMediaUri.value = item?.localConfiguration?.uri
        if (item != null) {
            _currentTitle.value = item.mediaMetadata.title?.toString()
            _currentArtist.value = item.mediaMetadata.artist?.toString() ?: item.mediaMetadata.albumArtist?.toString()
            _currentArtworkUri.value = item.mediaMetadata.artworkUri?.toString()
            _currentPlaylist.value = item.mediaMetadata.albumTitle?.toString()
        } else {
            _currentTitle.value = null
            _currentArtist.value = null
            _currentArtworkUri.value = null
            _currentPlaylist.value = null
        }
        _currentPositionMs.value = c.currentPosition.coerceAtLeast(0L)
        _durationMs.value = c.duration.coerceAtLeast(0L)
        _shuffleEnabled.value = c.shuffleModeEnabled
        _repeatMode.value = c.repeatMode
        if (sleepTimerEndsAtMs > 0L) _sleepTimerRemainingMs.value = sleepTimerRemainingMsValue()
    }

    companion object {
        private const val TICKER_INTERVAL_MS = 500L

        /** Past this point, "previous" restarts the track instead of skipping back. */
        private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    }
}
