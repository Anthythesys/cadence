package com.cadence.app.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.recommend.DiscoveryTrack
import com.cadence.app.recommend.topGenresFrom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Media3 [MediaLibraryService] backed player service for Cadence.
 *
 * Responsibilities:
 * - Hold an [ExoPlayer] instance and a [ResolvingDataSource.Factory] that resolves
 *   `app://videoId` URIs via [ResilientStreamResolver] (refresh + retry) while passing
 *   local `file://` / `content://` URIs through unchanged.
 * - Load the entire persisted queue into the player playlist with real [MediaMetadata]
 *   so the controller / lock screen show correct titles even when a stream is unresolved.
 * - On player errors: below [AppSettings.maxConsecutiveErrors], invalidate the failed
 *   video id and re-prepare (the resolver refreshes credentials and retries); at the limit,
 *   skip to the next item.
 * - Publish a [MediaLibraryService.MediaLibrarySession] so a [androidx.media3.session.MediaController]
 *   can drive transport controls. The service manages its own foreground notification
 *   (channel [DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID]) while a controller
 *   is connected — the library's documented pattern for [MediaLibraryService].
 *
 * Dependencies come from [CadenceApp] so the service keeps the no-arg constructor
 * Android requires.
 */
@OptIn(UnstableApi::class)
class CadencePlayerService : MediaLibraryService() {

    private val tag: String = "CadencePlayerService"

    private var player: ExoPlayer? = null
    private var mediaLibrarySession: MediaLibraryService.MediaLibrarySession? = null
    private var settings: AppSettings? = null
    private var resolver: ResilientStreamResolver? = null
    private val consecutiveErrors = AtomicInteger(0)
    private val sessionLock = Any()

    // Guard so onDestroy never unregisters a receiver that was never registered.
    private var audioBecomingNoisyRegistered = false

    /**
     * Pauses playback when the audio output is lost — wired headphone unplug,
     * Bluetooth headset disconnect, or any switch back to the device speaker.
     *
     * [AudioManager.ACTION_AUDIO_BECOMING_NOISY] is the canonical signal for this and
     * covers both wired and Bluetooth outputs (unlike ACTION_HEADSET_PLUG, which is
     * sticky and only reports plug events). Dynamically registered here so no manifest
     * receiver is needed; delivery is on the main thread, which is where player calls
     * must happen.
     */
    private val audioBecomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            val current = player ?: return
            if (current.isPlaying) {
                Log.d(tag, "Audio output lost — pausing playback")
                current.pause()
            }
        }
    }

    // Loudness (LUFS) of each resolved stream, keyed by video id. Populated lazily by
    // the ResolvingDataSource.Resolver after a successful resolve; consumed by
    // applyVolumeNormalization on item transitions. A null entry means "no loudness
    // metadata" and disables normalization for that item (we never store a null value —
    // absence from the map is the "unknown" signal).
    private val loudnessDbMap = java.util.concurrent.ConcurrentHashMap<String, Double>()

    /** App-scope for history writes: never block the main (player) thread. */
    private val serviceScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    // Tracks the item that was current before the most recent transition, so the
    // listener can record the PREVIOUS item when it completed (reason == AUTO).
    private var lastMediaItem: MediaItem? = null

    // Real-time queue index & position kept in sync with the player timeline.
    private var queueIndex = 0
    private var queuePositionMs = 0L

    /** Previous live timeline ids, used to detect user removals. */
    private var lastTimelineIds: Set<String>? = null
    private var playlistItemCount = 0

    private val playerListener = object : Player.Listener {
        // Guard against duplicate history records for the same media item.
        private var lastRecordedMediaId: String? = null

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Track real-time queue index + position as the timeline moves.
            player?.let { exoPlayer ->
                val currentItem = exoPlayer.currentMediaItem
                if (currentItem != null) {
                    queueIndex = exoPlayer.currentMediaItemIndex.coerceIn(0, (exoPlayer.mediaItemCount - 1).coerceAtLeast(0))
                    queuePositionMs = exoPlayer.currentPosition
                }
            }

            // When the transition reason is AUTO, [lastMediaItem] is the item that
            // just finished (the player has already moved to [mediaItem]).
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                lastMediaItem?.let { prev ->
                    if (prev.mediaId != lastRecordedMediaId) {
                        recordHistory(
                            prev.mediaId,
                            prev.mediaMetadata.durationMs ?: 0L,
                            prev.mediaMetadata.title?.toString(),
                            prev.mediaMetadata.artist?.toString(),
                            prev.mediaMetadata.artworkUri?.toString()
                        )
                        lastRecordedMediaId = prev.mediaId
                    }
                }
            }
            // Keep the persisted queue's artwork in sync with what the player holds.
            persistTimeline()
            lastMediaItem = mediaItem
            // Re-apply volume for the newly active item (loudness may now be known).
            applyVolumeNormalization()

            // Warm the stream cache for the tracks that come after this one so
            // the next hand-off (auto or user) starts without a resolution round-trip.
            prefetchUpcomingStreams()

            // Auto-queue: if enabled and we're near the end, fill from local pool.
            attemptAutoQueue()
        }

        // Any caller (Controller / library screen) that hands the player a new playlist
        // updates the timeline; keep the persisted queue's index and artwork in sync with it.
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // Diff the timeline to see which tracks the user just removed, so
            // auto-queue does not immediately add them straight back.
            recordRemovedTracks()
            player?.let { exoPlayer ->
                val currentItem = exoPlayer.currentMediaItem
                if (currentItem != null) {
                    queueIndex = exoPlayer.currentMediaItemIndex.coerceIn(0, (exoPlayer.mediaItemCount - 1).coerceAtLeast(0))
                    queuePositionMs = exoPlayer.currentPosition
                }
            }
            persistTimeline()
            // Filling the queue from a new playlist/search, or starting with a
            // short restored queue, must also top it up — not only on track
            // transitions. (attemptAutoQueue returns immediately once the buffer
            // is full, so this cannot recurse.)
            attemptAutoQueue()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                lastMediaItem?.let { item ->
                    if (item.mediaId != lastRecordedMediaId) {
                        recordHistory(
                            item.mediaId,
                            item.mediaMetadata.durationMs ?: 0L,
                            item.mediaMetadata.title?.toString(),
                            item.mediaMetadata.artist?.toString(),
                            item.mediaMetadata.artworkUri?.toString()
                        )
                        lastRecordedMediaId = item.mediaId
                    }
                }
            }
            if (playbackState == Player.STATE_READY) consecutiveErrors.set(0)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Pause when headphones/Bluetooth are disconnected so audio never blares
        // out of the device speaker. RECEIVER_NOT_EXPORTED is required on API 33+.
        ContextCompat.registerReceiver(
            this,
            audioBecomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        audioBecomingNoisyRegistered = true
        // Pre-create the session eagerly; onGetSession() would also create it lazily
        // on the first controller connection.
        ensureSession()
    }

    /**
     * Returns the [MediaLibraryService.MediaLibrarySession], building it on first use.
     * [MediaSessionService] calls this (with a [MediaSession.ControllerInfo]) whenever a
     * controller connects and registers the returned session via [addSession].
     */
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibraryService.MediaLibrarySession? {
        return ensureSession()
    }

    /** Idempotently builds the player, loads the queue and publishes the session. */
    private fun ensureSession(): MediaLibraryService.MediaLibrarySession? {
        synchronized(sessionLock) {
            mediaLibrarySession?.let { return it }
            val app = CadenceApp.getInstance(this)
            if (app == null) {
                Log.e(tag, "CadenceApp unavailable; player session not created")
                return null
            }
            val appSettings = SettingsStore.load(
                getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
            )
            val streamResolver = app.resolver
            val exoPlayer = buildPlayer(streamResolver)
            exoPlayer.addListener(playerListener)
            loadQueue(exoPlayer, app.queueRepository)

            val callback = object : MediaLibraryService.MediaLibrarySession.Callback {
                // Library browsing (onGetLibraryRoot, onGetItem, ...) is unused: Cadence
                // exposes transport controls only; those callbacks keep their defaults.

                // Grant every default session/library/player command PLUS our custom
                // audio-output command. MediaControllerImpl rejects a custom command that
                // is not in the controller's availableSessionCommands ("Controller isn't
                // allowed to call custom session command"), so it must be declared here.
                override fun onConnect(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val audioCommand = SessionCommand(ACTION_SET_AUDIO_OUTPUT, Bundle.EMPTY)
                    val likeCommand = SessionCommand(ACTION_LIKE, Bundle.EMPTY)
                    val available = SessionCommands.Builder()
                        .addSessionCommands(
                            MediaSession.ConnectionResult
                                .DEFAULT_SESSION_AND_LIBRARY_COMMANDS.commands
                        )
                        .add(audioCommand)
                        .add(likeCommand)
                        .build()
                    return MediaSession.ConnectionResult.accept(
                        available,
                        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                    )
                }

                /**
                 * Handles [ACTION_SET_AUDIO_OUTPUT]: the client describes the chosen
                 * output, which is resolved back to an [AudioDeviceInfo] with
                 * [AudioManager.getDevices] and applied to the player's preferred audio
                 * output device. "Automatic" clears the preference.
                 *
                 * Also handles [ACTION_LIKE]: toggles the like state for the currently
                 * playing track.
                 */
                override fun onCustomCommand(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): com.google.common.util.concurrent.ListenableFuture<SessionResult> {
                    if (customCommand.customAction == ACTION_SET_AUDIO_OUTPUT) {
                        val device = AudioOutputs.deviceFrom(
                            args,
                            this@CadencePlayerService
                        )
                        if (device == null && !args.getBoolean(EXTRA_AUDIO_OUTPUT_AUTOMATIC, false)) {
                            Log.w(tag, "Selected audio output is no longer connected")
                            return com.google.common.util.concurrent.Futures.immediateFuture(
                                SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE)
                            )
                        }
                        applyPreferredAudioOutput(device)
                        return com.google.common.util.concurrent.Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_SUCCESS)
                        )
                    }
                    if (customCommand.customAction == ACTION_LIKE) {
                        val app = CadenceApp.getInstance(this@CadencePlayerService)
                        val currentItem = player?.currentMediaItem
                        val mediaId = currentItem?.mediaId
                        val title = currentItem?.mediaMetadata?.title?.toString()
                        val artist = currentItem?.mediaMetadata?.artist?.toString()
                        if (app != null && mediaId != null && title != null && artist != null) {
                            // Toggle like on IO thread
                            serviceScope.launch {
                                val nowLiked = app.likedSongs.toggle(mediaId, title, artist)
                                // If we just liked it and it was previously disliked, clear the dislike
                                if (nowLiked && app.dislikedSongs.isDisliked(title, artist)) {
                                    app.dislikedSongs.remove(title, artist)
                                }
                            }
                        }
                        return com.google.common.util.concurrent.Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_SUCCESS)
                        )
                    }
                    return com.google.common.util.concurrent.Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED)
                    )
                }
            }
            val session = MediaLibraryService.MediaLibrarySession.Builder(this, exoPlayer, callback)
                .setId(SESSION_ID)
                .build()

            this.settings = appSettings
            this.resolver = streamResolver
            this.player = exoPlayer
            this.mediaLibrarySession = session
            addSession(session)
            // Fall back to the last explicit output if that device is still connected.
            restorePreferredAudioOutput()
            // Pre-warm the stream cache for the upcoming tracks so pressing play
            // (or the first hand-off) does not stall on a resolution round-trip.
            prefetchUpcomingStreams()
            return session
        }
    }

    /**
     * ExoPlayer wired to a [ResolvingDataSource.Factory]: `app://videoId` specs are resolved
     * through [streamResolver] (a suspend call wrapped in [runBlocking], as in the earlier
     * prototype); every other scheme (http, https, file, content) passes through the
     * default data source chain.
     */
    /**
     * Apply ReplayGain-lite volume normalization to the current item if enabled in
     * settings. Gain is derived from the resolved stream's loudness (LUFS), clamped
     * so we never amplify above full volume.
     */
    private fun applyVolumeNormalization() {
        if (settings?.normalizeVolume != true) {
            player?.setVolume(1f)
            return
        }
        val videoId = player?.currentMediaItem?.mediaId ?: return
        val loudnessDb = loudnessDbMap[videoId] ?: return
        val gain = 10.0.pow((TARGET_LUFS - loudnessDb) / 20.0).toFloat().coerceIn(0.1f, 1.0f)
        player?.setVolume(gain)
    }

    // Record playback history safely on the IO dispatcher.
    private fun recordHistory(
        trackId: String,
        completedMs: Long,
        title: String? = null,
        artist: String? = null,
        thumbnailUrl: String? = null
    ) {
        // An id-less media item could not be resolved when it played, so it must not
        // become an id-less history row either — that row is what re-seeded the empty
        // host (`app://`) URIs that break playback.
        if (trackId.isBlank()) {
            Log.w(tag, "Skipped a history record with no track id")
            return
        }
        serviceScope.launch {
            try {
                CadenceApp.getInstance(this@CadencePlayerService)?.history?.record(
                    trackId, completedMs, title, artist, thumbnailUrl
                )
            } catch (e: Exception) {
                Log.e(tag, "Failed to record history for $trackId", e)
            }
        }
    }

    /**
     * If autoQueueEnabled and remaining items are within queueLookahead of the end,
     * append picks from a 25% new / 75% played mix built by DiscoveryRepository.
     * New tracks come from top artists via YouTube search; played tracks from history
     * + playlist songs not already in the LIVE timeline. Suspend work runs in
     * serviceScope (Dispatchers.IO), then the resulting media items are appended on
     * the main thread. Preserves live-id dedupe, blank-id filtering, and convergence.
     */
    /**
     * Remembers tracks the user explicitly removed from the queue so auto-queue
     * does not immediately put them back.
     *
     * Media3 has no "item removed" callback, so the previous id set is diffed
     * against the live one. A timeline shrink is NOT always a removal: starting a
     * song from search, opening a playlist, or clearing the queue all call
     * setMediaItems/clearMediaItems and replace the timeline. Treating those as
     * removals suppressed hundreds of songs at once and starved auto-queue.
     *
     * Only a *pure* deletion with no new ids and at most a couple of removed ids
     * counts as a deliberate removal (swipe-to-remove / remove_song).
     */
    private fun recordRemovedTracks() {
        val exoPlayer = player ?: return
        val current = (0 until exoPlayer.mediaItemCount)
            .mapNotNull { exoPlayer.getMediaItemAt(it).mediaId }
            .filter { it.isNotBlank() }
            .toSet()
        val removed = TimelineDiff.removedIds(lastTimelineIds, current, MAX_SUPPRESSED_PER_EVENT)
        if (removed.isNotEmpty()) {
            val app = CadenceApp.getInstance(this) ?: return
            removed.forEach { id -> app.suppressedTracks.suppress(id) }
        }
        lastTimelineIds = current
    }

    private fun attemptAutoQueue() {
        if (settings?.autoQueueEnabled != true) return
        val player = this.player ?: return
        if (player.currentMediaItem == null) return
        val lookahead = settings?.queueLookahead ?: 5
        // Remaining items AFTER the current one in the LIVE timeline (the player is the
        // source of truth); the persisted file is mirrored from it by persistTimeline().
        val remaining = (player.mediaItemCount - 1 - player.currentMediaItemIndex).coerceAtLeast(0)
        if (remaining > lookahead) return // we still have buffer

        val liveIds = (0 until player.mediaItemCount)
            .mapNotNull { player.getMediaItemAt(it).mediaId }
            .filter { it.isNotBlank() }
            .toSet()

        val needed = lookahead - remaining
        if (needed <= 0) return

        // Snapshot the liveIds and needed count for the coroutine.
        // The actual suspend work (search + mix) runs in serviceScope on IO.
        serviceScope.launch {
            val app = CadenceApp.getInstance(this@CadencePlayerService) ?: return@launch

            // Songs the user removed from the queue on purpose must not be auto-queued
            // again for a while; without this they reappear within seconds.
            val suppressedIds = runCatching { app.suppressedTracks.suppressedIds() }
                .getOrDefault(emptySet())

            // Build playedTracks from history + playlist songs, mapped to DiscoveryTrack.
            val recentEntries = app.history?.recentEntries(50) ?: emptyList()
            val playlistSongs = app.playlistRepository?.load() ?: emptyList()

            val genreOf: (String, String) -> String? = { title, artist ->
                try {
                    app.genreCatalog.get(title, artist)?.genre
                } catch (e: Exception) {
                    null // a best-effort cache read must never break auto-queue
                }
            }
            val playedTracks = mutableListOf<DiscoveryTrack>()
            for (entry in recentEntries) {
                if (entry.trackId.isBlank() || liveIds.contains(entry.trackId)) continue
                if (SongFilters.isNonMusic(entry.title.orEmpty(), entry.artist.orEmpty())) continue
                playedTracks += DiscoveryTrack(
                    id = entry.trackId,
                    title = entry.title ?: "",
                    artist = entry.artist ?: "",
                    thumbnailUrl = entry.thumbnailUrl,
                    isNew = false,
                    genre = genreOf(entry.title ?: "", entry.artist ?: "")
                )
            }
            for (playlist in playlistSongs) {
                for (ps in playlist.songs) {
                    if (ps.id.isBlank() || liveIds.contains(ps.id)) continue
                    if (SongFilters.isNonMusic(ps.title, ps.artist)) continue
                    playedTracks += DiscoveryTrack(
                        id = ps.id,
                        title = ps.title,
                        artist = ps.artist,
                        thumbnailUrl = ps.thumbnailUrl,
                        isNew = false,
                        genre = genreOf(ps.title, ps.artist)
                    )
                }
            }
            // A disliked song is never queued automatically (it can still be played manually).
            app.discoveryRepository.setDislikedPredicate(app.dislikedSongs::isDisliked)
            val dislikes = app.dislikedSongs::isDisliked
            val playedDeduped = playedTracks.distinctBy { it.id }
                .filterNot { dislikes(it.title, it.artist) }
                .filterNot { it.id in suppressedIds }

            // Most frequent catalog genres + the user's preferred genre chips, capped
            // at 5. With no genres derived yet this is empty and sourcing stays artist-only.
            val topGenres = try {
                topGenresFrom(app.genreCatalog.entries(), settings?.preferredGenres.orEmpty())
            } catch (e: Exception) {
                settings?.preferredGenres.orEmpty().take(5)
            }

            // Top ~8 artists by frequency in playedTracks (same pool used for new tracks).
            val topArtists = playedDeduped.asSequence()
                .map { it.artist.trim() }
                .filter { it.isNotEmpty() }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
                .take(8)
                .toList()

            // Fetch new tracks from top artists AND top genres, excluding live + played ids.
            val excludeIds = liveIds + playedDeduped.map { it.id }.toSet() + suppressedIds
            val newTracks = app.discoveryRepository.newFromTopArtists(topArtists, emptyList(), excludeIds, needed, topGenres)

            // Mix 25% new / 75% played, seeded per day for stability.
            val seed = System.currentTimeMillis() / 86_400_000L // daily epoch
            val mixed = app.discoveryRepository.mix(newTracks, playedDeduped, newPercent = 25, count = needed, seed = seed)

            if (mixed.isEmpty()) return@launch

            // Build media items and append on the main thread.
            val mediaItems = mixed.map { track ->
                buildMediaItem(
                    id = track.id,
                    title = track.title,
                    artist = track.artist,
                    thumbnailUrl = track.thumbnailUrl,
                    localFile = null // discovery tracks are online-only
                )
            }

            withContext(Dispatchers.Main) {
                val exoPlayer = this@CadencePlayerService.player ?: return@withContext
                exoPlayer.addMediaItems(mediaItems)
                Log.d(tag, "Auto-queue added ${mediaItems.size} songs (remaining $remaining, 25% new)")
            }
        }
    }

    /**
     * Makes the persisted queue mirror the player's live timeline.
     *
     * The player is the source of truth: [enriched] contains every playable item in the
     * timeline, including ones [QueueRepository] has never seen, and drops rows that are
     * no longer in the timeline. Rows that already exist keep their persisted metadata
     * and only absorb metadata the player holds (artwork above all, plus
     * title/artist/duration when the stored song lacks them). The live queue index and
     * position are persisted with that list, so the Queue tab's "now playing" row and
     * restart resume point follow the player.
     *
     * The timeline is snapshotted on the main thread (player calls aren't thread-safe)
     * and the file write happens on [Dispatchers.IO]. A blank-id item is not playable
     * and is skipped.
     */
    private fun persistTimeline() {
        val exoPlayer = player ?: return
        val timeline = ArrayList<MediaItem>(exoPlayer.mediaItemCount)
        for (i in 0 until exoPlayer.mediaItemCount) {
            timeline.add(exoPlayer.getMediaItemAt(i))
        }
        if (timeline.isEmpty()) return
        val liveIndex = queueIndex
        val livePositionMs = queuePositionMs
        serviceScope.launch {
            try {
                val repo = CadenceApp.getInstance(this@CadencePlayerService)?.queueRepository ?: return@launch
                val (state, songs) = repo.load() ?: return@launch
                val enriched = timeline.mapNotNull { item ->
                    if (item.mediaId.isBlank()) {
                        Log.w(tag, "Skipped a queue item with no track id")
                        return@mapNotNull null
                    }
                    val existing = songs.firstOrNull { item.matchesQueuedSong(it) }
                    item.toQueuedSong(existing)
                }
                if (enriched.isEmpty()) return@launch
                val savedIndex = liveIndex.coerceIn(0, enriched.size - 1)
                val savedState = state.copy(index = savedIndex, positionMs = livePositionMs)
                if (savedState != state || enriched != songs) repo.save(savedState, enriched)
            } catch (e: Exception) {
                Log.e(tag, "Failed to persist queue metadata", e)
            }
        }
    }

    /** Snapshots a player timeline [MediaItem] as a [QueuedSong], preserving [existing] fields. */
    private fun MediaItem.toQueuedSong(existing: QueuedSong?): QueuedSong {
        val isLocal = localConfiguration?.uri?.scheme?.let { it == "file" || it == "content" } == true
        val localUri = if (isLocal) localConfiguration?.uri?.toString() else null
        val base = existing ?: QueuedSong(
            id = mediaId,
            title = "",
            artist = "",
            durationMs = 0,
            localUri = localUri,
            needsResolution = localUri == null,
            source = if (localUri == null) "youtube" else "local"
        )
        return base.copy(
            id = mediaId,
            title = songTitleOr(base.title),
            artist = songArtistOr(base.artist),
            durationMs = if (base.durationMs > 0) {
                base.durationMs
            } else {
                (mediaMetadata.durationMs ?: 0L).toInt().coerceAtLeast(0)
            },
            // Local tracks must keep their local path, and app:// tracks must not
            // acquire one: these flags decide how [loadQueue] rebuilds the item.
            localUri = localUri ?: base.localUri,
            needsResolution = localUri == null,
            thumbnailUrl = base.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: mediaMetadata.artworkUri?.toString()?.takeIf { it.isNotBlank() }
        )
    }

    /** True when [this] item is the player's copy of [song]. */
    private fun MediaItem.matchesQueuedSong(song: QueuedSong): Boolean {
        if (mediaId == song.id) return true
        val uri = localConfiguration?.uri ?: return false
        if (uri.scheme == "app") return uri.host == song.id
        // Local tracks keep their path in localUri; the player sees file:///content:// URIs.
        return !song.localUri.isNullOrBlank() && (uri.path == song.localUri || uri.toString() == song.localUri)
    }

    private fun MediaItem?.songTitleOr(fallback: String): String =
        this?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() } ?: fallback

    private fun MediaItem?.songArtistOr(fallback: String): String =
        this?.mediaMetadata?.artist?.toString()?.takeIf { it.isNotBlank() } ?: fallback

    /**
     * Warms the stream-URL cache for the next [AppSettings.streamPrefetchCount]
     * online tracks queued after the current one, so an item hand-off is a cache
     * hit instead of a fresh Innertube round-trip (making transitions near-instant).
     * `resolver.resolve` is a no-op on a cache hit, so repeated calls are cheap and
     * self-throttle. The ids are read on the calling (main) thread; the actual
     * resolves run in [serviceScope].
     */
    private fun prefetchUpcomingStreams() {
        val exoPlayer = player ?: return
        val resolver = resolver ?: return
        val count = settings?.streamPrefetchCount ?: 2
        if (count <= 0) return
        val ids = StreamPrefetch
            .upcomingIndices(exoPlayer.currentMediaItemIndex, exoPlayer.mediaItemCount, count)
            .map { exoPlayer.getMediaItemAt(it) }
            .filter { it.localConfiguration?.uri?.scheme == "app" }
            .map { it.mediaId }
            .filter { it.isNotBlank() }
        if (ids.isEmpty()) return
        Log.d(tag, "Prefetching ${ids.size} upcoming stream(s)")
        serviceScope.launch {
            ids.forEach { id ->
                // Warm the cache; the result is intentionally discarded — the real
                // playback read will find it already in StreamUrlCache.
                runCatching { resolver.resolve(id) }
            }
        }
    }

    private fun buildPlayer(streamResolver: ResilientStreamResolver): ExoPlayer {
        val httpFactory = DefaultHttpDataSource.Factory().apply {
            setUserAgent("Cadence/1.0")
        }
        // DefaultDataSource.Factory(context, httpFactory) also registers file:// and
        // content:// data sources, so local tracks play through the same factory.
        val baseFactory = DefaultDataSource.Factory(this, httpFactory)
        val resolverCallback = ResolvingDataSource.Resolver { dataSpec: DataSpec ->
            val uri = dataSpec.uri
            if (uri != null && uri.scheme == "app") {
                // `app://` with an empty (or missing) host carries no video id, so
                // resolving "" would only surface later as an opaque source error.
                // Fail fast with a clear message and let handlePlayerError() own the
                // recovery instead.
                val videoId = uri.host
                if (videoId.isNullOrBlank()) {
                    Log.w(tag, "No video id in $uri — failing the item")
                    throw androidx.media3.datasource.HttpDataSource.HttpDataSourceException(
                        "No video id in $uri",
                        dataSpec,
                        androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        0
                    )
                }
                val result = runBlocking { streamResolver.resolve(videoId) }
                when (result) {
                    is ResilientStreamResolver.ResolverResult.Success -> {
                        // Remember the resolved stream's loudness (if any) so the player
                        // can apply ReplayGain-lite normalization once this item becomes
                        // current. Storing a null is a no-op: absence == "unknown".
                        result.loudnessDb?.let { loudnessDbMap[videoId] = it }
                        val resolved = dataSpec.withUri(Uri.parse(result.url))
                        // The extracted audio URL often requires the client's headers
                        // (User-Agent/Referer/...). withUri preserves the spec's
                        // existing headers; withAdditionalHeaders merges the required
                        // ones on top, overriding the factory's default User-Agent.
                        if (result.headers.isEmpty()) resolved
                        else resolved.withAdditionalHeaders(result.headers)
                    }
                    else -> {
                        // Clear the short negative cache right here: when the same
                        // DataSpec is retried by the error handler, the resolver must
                        // perform a fresh credential refresh + retry rather than
                        // short-circuiting with "Recently failed; retry later".
                        streamResolver.invalidate(videoId)
                        // Never hand ExoPlayer an `app://` URI: it has no HTTP handler
                        // for that scheme ("unknown protocol: app"). Fail fast with a
                        // clear PlaybackException so handlePlayerError() owns recovery.
                        throw androidx.media3.datasource.HttpDataSource.HttpDataSourceException(
                            "Stream resolution failed for $videoId: ${(result as ResilientStreamResolver.ResolverResult.Failure).reason}",
                            dataSpec,
                            androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                            0
                        )
                    }
                }
            } else {
                dataSpec
            }
        }
        val dataSourceFactory = ResolvingDataSource.Factory(baseFactory, resolverCallback)

        // Gapless playback: consecutive items in the progressive source chain hand
        // over with no pause; the last item of the playlist loops back to the
        // first instead of stopping. (Crossfading is not implemented.)
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setPauseAtEndOfMediaItems(false)
            .build()
    }

    /**
     * Load ALL queued songs into the playlist with real metadata. Online songs become
     * `app://<id>` (resolved lazily); local songs use their [QueuedSong.localUri].
     */
    private fun loadQueue(exoPlayer: ExoPlayer, queueRepository: QueueRepository) {
        val loaded = queueRepository.load()
        val persisted = loaded?.second.orEmpty()
        if (persisted.isEmpty()) {
            Log.i(tag, "Queue empty; nothing loaded into the player")
            return
        }
        // A song with no id becomes an `app://` URI with an empty host, which no data
        // source can resolve — it is unplayable, so filter it out before building the
        // player's playlist instead of failing on it later.
        // Also drop podcasts/episodes and aggregators left over in a queue saved by
        // an older build; they are not music and must not play or be auto-queued.
        val songs = persisted.filter {
            it.id.isNotBlank() && !SongFilters.isNonMusic(it.title, it.artist)
        }
        if (songs.isEmpty()) {
            Log.i(
                tag,
                "Queue has no playable tracks (all ${persisted.size} lack an id); " +
                    "nothing loaded into the player"
            )
            return
        }
        if (songs.size != persisted.size) {
            Log.d(
                tag,
                "Skipped ${persisted.size - songs.size} queue track(s) with no id — unplayable"
            )
        }
        val state = loaded?.first
        val items = songs.map { song ->
            val uri = when {
                song.needsResolution || song.localUri.isNullOrBlank() -> "app://${song.id}"
                else -> song.localUri!!
            }
            val meta = MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artist)
            song.playlistName?.takeIf { it.isNotBlank() }?.let { meta.setAlbumTitle(it) }
            // Artwork rides along with the item so the notification / controller and
            // the timeline persistence below keep it across restarts.
            song.thumbnailUrl?.let { url -> meta.setArtworkUri(Uri.parse(url)) }
            MediaItem.Builder()
                .setUri(uri)
                .setMediaId(song.id)
                .setMediaMetadata(meta.build())
                .build()
        }
        val startIndex = state?.index?.coerceIn(0, items.size - 1) ?: 0
        val startPositionMs = state?.positionMs?.takeIf { it >= 0L } ?: 0L
        exoPlayer.setMediaItems(items, startIndex, startPositionMs)
        exoPlayer.prepare()
        // Do NOT auto-play on cold start; respect user intent.
        // User explicitly pressing play will start playback.
        // Seed the "previous item" pointer so the first natural completion is
        // recorded too (onMediaItemTransition fires only on transitions).
        lastMediaItem = items[startIndex]
        playlistItemCount = items.size
    }

    /**
     * Error policy: below [AppSettings.maxConsecutiveErrors] the failing video id is
     * invalidated (positive + negative caches) and the current item re-prepares, so the
     * resolver refreshes credentials and retries with a fresh nonce. At the limit the
     * player skips to the next queued item instead of looping on the broken one.
     */
    private fun handlePlayerError(error: PlaybackException) {
        val exoPlayer = player ?: return
        Log.w(tag, "Playback error ${error.errorCodeName}: ${error.message}")
        val limit = settings?.maxConsecutiveErrors ?: AppSettings().maxConsecutiveErrors
        if (consecutiveErrors.incrementAndGet() > limit) {
            consecutiveErrors.set(0)
            if (exoPlayer.hasNextMediaItem()) exoPlayer.seekToNextMediaItem()
            return
        }
        // Invalidate the failed stream so the next prepare goes through a fresh
        // credential refresh + retry. Invalidating clears BOTH the positive URL
        // cache and the short negative cache, which otherwise short-circuits the
        // retry with "Recently failed; retry later".
        val uri = exoPlayer.currentMediaItem?.localConfiguration?.uri
        if (uri != null && uri.scheme == "app") {
            val videoId = uri.host
            if (videoId != null) resolver?.invalidate(videoId)
        }
        exoPlayer.prepare()
        exoPlayer.play()
    }

    /**
     * Applies [device] as ExoPlayer's preferred audio output device. A null [device]
     * (or an unknown one) releases the preference and lets Android route normally.
     *
     * This is the real media3 1.5.1 routing API: `ExoPlayer.setPreferredAudioDevice`
     * ([androidx.media3.exoplayer.ExoPlayer], `@UnstableApi`, `@RequiresApi(23)`). It is
     * NOT part of [androidx.media3.common.Player], so a [androidx.media3.session
     * .MediaController] cannot reach it directly — the UI sends it here as the custom
     * command handled above.
     *
     * Player calls are main-thread only; every caller of this runs on the main thread
     * (onCustomCommand, and [ensureSession] from onCreate).
     */
    @Suppress("DEPRECATION")
    private fun applyPreferredAudioOutput(device: AudioDeviceInfo?) {
        val exoPlayer = player ?: return
        // Persist the selection so it can be re-applied on the next service start.
        persistAudioOutputRoute(device)
        try {
            exoPlayer.setPreferredAudioDevice(device)
            Log.i(
                tag,
                if (device == null) {
                    "Audio output handed back to the system"
                } else {
                    "Audio output switched to ${AudioOutputs.label(device)}"
                }
            )
        } catch (e: Throwable) {
            // A device can vanish between enumeration and this call (unplugged BT sink).
            Log.w(tag, "Could not set preferred audio output device", e)
        }
    }

    /** Remembers the last explicit choice under a stable key, or clears it. */
    private fun persistAudioOutputRoute(device: AudioDeviceInfo?) {
        getSharedPreferences(AUDIO_OUTPUT_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(
                KEY_AUDIO_OUTPUT_ROUTE,
                device?.let { AudioOutputRouteKey.fromDevice(it).serialize() }
            )
            .apply()
    }

    /**
     * Best-effort re-apply of the last explicit choice when the service starts: the
     * player is rebuilt on every service start, so the preference would otherwise be
     * lost. A device that is no longer connected is skipped (the key stays, so
     * reunplugging the same output and restarting playback restores it).
     */
    private fun restorePreferredAudioOutput() {
        val saved = AudioOutputRouteKey.parse(
            getSharedPreferences(AUDIO_OUTPUT_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_AUDIO_OUTPUT_ROUTE, null)
        ) ?: return
        val device = AudioOutputs.find(saved, this)
        if (device == null) {
            Log.i(tag, "Saved audio output ${saved.type} (${saved.address}) is not connected")
            return
        }
        try {
            player?.setPreferredAudioDevice(device)
            Log.i(tag, "Restored audio output: ${AudioOutputs.label(device)}")
        } catch (e: Throwable) {
            Log.w(tag, "Could not restore the preferred audio output device", e)
        }
    }

    /**
     * [MediaSessionService] posts its notification on channel
     * [DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID]; create it once so the
     * foreground notification is visible on API 26+.
     */
    private fun createNotificationChannel() {
        val manager: NotificationManager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            "Media playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Cadence playback controls"
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        if (audioBecomingNoisyRegistered) {
            unregisterReceiver(audioBecomingNoisyReceiver)
            audioBecomingNoisyRegistered = false
        }
        synchronized(sessionLock) {
            mediaLibrarySession?.release()
            mediaLibrarySession = null
            player?.release()
            player = null
        }
        super.onDestroy()
    }

    // internal (not private) so the player UI can build the same custom command / extras.
    internal companion object {
        const val SESSION_ID = "cadence"
        // Must match SettingsScreen's PREFERENCES_FILE.
        const val PREFERENCES_FILE = "com.cadence.app.prefs"
        // ReplayGain-lite target loudness (LUFS) used for volume normalization.
        const val TARGET_LUFS = -14.0

        /** Max ids that may be suppressed in one timeline diff (above this it's a replacement). */
        const val MAX_SUPPRESSED_PER_EVENT = 2

        /** Custom session action driving audio-output switching from the player menu. */
        const val ACTION_SET_AUDIO_OUTPUT = "com.cadence.app.action.SET_AUDIO_OUTPUT"

        /** Custom session action to toggle like on the current track. */
        const val ACTION_LIKE = "com.cadence.app.action.LIKE"

        /** Bundle keys describing the selected output (an [AudioDeviceInfo] is not Parcelable). */
        const val EXTRA_AUDIO_OUTPUT_TYPE = "com.cadence.app.extra.AUDIO_OUTPUT_TYPE"
        const val EXTRA_AUDIO_OUTPUT_ADDRESS = "com.cadence.app.extra.AUDIO_OUTPUT_ADDRESS"
        const val EXTRA_AUDIO_OUTPUT_PRODUCT = "com.cadence.app.extra.AUDIO_OUTPUT_PRODUCT"

        /** Set instead of the device keys to hand routing back to Android. */
        const val EXTRA_AUDIO_OUTPUT_AUTOMATIC = "com.cadence.app.extra.AUDIO_OUTPUT_AUTOMATIC"

        /** Preferences holding the last explicit audio-output selection. */
        const val AUDIO_OUTPUT_PREFS = "com.cadence.app.playback"
        const val KEY_AUDIO_OUTPUT_ROUTE = "audio.output.route"
    }
}

/**
 * Audio-output enumeration + labelling shared by the service (which applies the route)
 * and the player UI (which lists it). ExoPlayer's own routing API takes an
 * [AudioDeviceInfo], which is exactly what [AudioManager.getDevices] returns, so the
 * same objects flow from the dialog to the player.
 */
object AudioOutputs {

    /** Sound output devices attached right now, the phone speaker first. */
    fun list(context: Context): List<AudioDeviceInfo> {
        val manager = context.getSystemService(AudioManager::class.java) ?: return emptyList()
        // GET_DEVICES_OUTPUTS already returns sound outputs only.
        return manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .sortedBy { if (it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) 0 else 1 }
    }

    /** User-facing name for an output device: speaker/wired/Bluetooth labels, not type ints. */
    fun label(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line out (analog)"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Line out (digital)"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid"
        else -> device.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Audio output"
    }

    /** The connected output matching [key], or null when it is no longer attached. */
    internal fun find(key: AudioOutputRouteKey, context: Context): AudioDeviceInfo? =
        list(context).firstOrNull { key.matches(it) }

    /** Builds the custom-session-command bundle selecting [device] (null = system default). */
    fun selectionBundle(device: AudioDeviceInfo?): Bundle = Bundle().apply {
        if (device == null) {
            putBoolean(CadencePlayerService.EXTRA_AUDIO_OUTPUT_AUTOMATIC, true)
        } else {
            putInt(CadencePlayerService.EXTRA_AUDIO_OUTPUT_TYPE, device.type)
            putString(
                CadencePlayerService.EXTRA_AUDIO_OUTPUT_ADDRESS,
                device.address?.toString()
            )
            putString(
                CadencePlayerService.EXTRA_AUDIO_OUTPUT_PRODUCT,
                device.productName?.toString()
            )
        }
    }

    /** Inverse of [selectionBundle]; null when routing should stay automatic. */
    internal fun deviceFrom(args: Bundle, context: Context): AudioDeviceInfo? {
        if (args.getBoolean(CadencePlayerService.EXTRA_AUDIO_OUTPUT_AUTOMATIC, false)) return null
        val key = AudioOutputRouteKey(
            type = args.getInt(CadencePlayerService.EXTRA_AUDIO_OUTPUT_TYPE),
            address = args.getString(CadencePlayerService.EXTRA_AUDIO_OUTPUT_ADDRESS).orEmpty(),
            productName = args.getString(CadencePlayerService.EXTRA_AUDIO_OUTPUT_PRODUCT).orEmpty()
        )
        return AudioOutputs.find(key, context)
    }

    /** The custom session command the player UI sends to switch outputs. */
    fun command(): SessionCommand =
        SessionCommand(CadencePlayerService.ACTION_SET_AUDIO_OUTPUT, Bundle.EMPTY)

    /**
     * The output the service last pinned (and that is still connected), or null when
     * routing is left to Android — what the dialog shows as the checked row.
     */
    fun currentSelection(context: Context): AudioDeviceInfo? {
        val raw = context
            .getSharedPreferences(CadencePlayerService.AUDIO_OUTPUT_PREFS, Context.MODE_PRIVATE)
            .getString(CadencePlayerService.KEY_AUDIO_OUTPUT_ROUTE, null)
        return find(AudioOutputRouteKey.parse(raw) ?: return null, context)
    }
}

/**
 * Stable identity of an output device, so a remembered selection can be re-found in
 * [AudioManager.getDevices]. Wired outputs report an empty address, so the product name
 * is kept as the disambiguator there; BT sinks keep their address (MAC).
 */
internal data class AudioOutputRouteKey(
    val type: Int,
    val address: String,
    val productName: String
) {
    fun serialize(): String =
        listOf(type, address, productName).joinToString("|")

    fun matches(device: AudioDeviceInfo): Boolean =
        device.type == type &&
            device.productName?.toString() == productName &&
            (address.isEmpty() || device.address?.toString() == address)

    companion object {
        fun fromDevice(device: AudioDeviceInfo): AudioOutputRouteKey =
            AudioOutputRouteKey(
                type = device.type,
                address = device.address?.toString().orEmpty(),
                productName = device.productName?.toString().orEmpty()
            )

        fun parse(raw: String?): AudioOutputRouteKey? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split("|")
            if (parts.size < 3) return null
            return AudioOutputRouteKey(parts[0].toIntOrNull() ?: return null, parts[1], parts.drop(2).joinToString("|"))
        }
    }
}