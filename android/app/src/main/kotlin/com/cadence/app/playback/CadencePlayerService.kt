package com.cadence.app.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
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
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.recommend.DiscoveryTrack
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

            // Auto-queue: if enabled and we're near the end, fill from local pool.
            attemptAutoQueue()
        }

        // Any caller (Controller / library screen) that hands the player a new playlist
        // updates the timeline; keep the persisted queue's index and artwork in sync with it.
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            player?.let { exoPlayer ->
                val currentItem = exoPlayer.currentMediaItem
                if (currentItem != null) {
                    queueIndex = exoPlayer.currentMediaItemIndex.coerceIn(0, (exoPlayer.mediaItemCount - 1).coerceAtLeast(0))
                    queuePositionMs = exoPlayer.currentPosition
                }
            }
            persistTimeline()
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
                // exposes transport controls only; all callbacks keep their defaults.
            }
            val session = MediaLibraryService.MediaLibrarySession.Builder(this, exoPlayer, callback)
                .setId(SESSION_ID)
                .build()

            this.settings = appSettings
            this.resolver = streamResolver
            this.player = exoPlayer
            this.mediaLibrarySession = session
            addSession(session)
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

            // Build playedTracks from history + playlist songs, mapped to DiscoveryTrack.
            val recentEntries = app.history?.recentEntries(50) ?: emptyList()
            val playlistSongs = app.playlistRepository?.load() ?: emptyList()

            val playedTracks = mutableListOf<DiscoveryTrack>()
            for (entry in recentEntries) {
                if (entry.trackId.isBlank() || liveIds.contains(entry.trackId)) continue
                playedTracks += DiscoveryTrack(
                    id = entry.trackId,
                    title = entry.title ?: "",
                    artist = entry.artist ?: "",
                    thumbnailUrl = entry.thumbnailUrl,
                    isNew = false
                )
            }
            for (playlist in playlistSongs) {
                for (ps in playlist.songs) {
                    if (ps.id.isBlank() || liveIds.contains(ps.id)) continue
                    playedTracks += DiscoveryTrack(
                        id = ps.id,
                        title = ps.title,
                        artist = ps.artist,
                        thumbnailUrl = ps.thumbnailUrl,
                        isNew = false
                    )
                }
            }
            val playedDeduped = playedTracks.distinctBy { it.id }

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

            // Fetch new tracks from top artists, excluding live + played ids.
            val excludeIds = liveIds + playedDeduped.map { it.id }.toSet()
            val newTracks = app.discoveryRepository.newFromTopArtists(topArtists, excludeIds, needed)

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
        val songs = persisted.filter { it.id.isNotBlank() }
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
        synchronized(sessionLock) {
            mediaLibrarySession?.release()
            mediaLibrarySession = null
            player?.release()
            player = null
        }
        super.onDestroy()
    }

    private companion object {
        const val SESSION_ID = "cadence"
        // Must match SettingsScreen's PREFERENCES_FILE.
        const val PREFERENCES_FILE = "com.cadence.app.prefs"
        // ReplayGain-lite target loudness (LUFS) used for volume normalization.
        const val TARGET_LUFS = -14.0
    }
}