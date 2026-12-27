@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.cadence.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import coil.compose.AsyncImage
import com.cadence.app.CadenceApp
import com.cadence.app.data.Artwork
import com.cadence.app.data.DownloadedSong
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.PlaybackController
import com.cadence.app.recommend.DiscoveryRepository
import com.cadence.app.recommend.DiscoveryTrack
import com.cadence.app.recommend.ListeningHistory
import com.cadence.app.recommend.MetadataRecommender
import com.cadence.app.recommend.topGenresFrom
import com.cadence.app.playback.QueuedSong
import com.cadence.app.playback.SongFilters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.random.Random

private const val RECOMMENDATION_COUNT = 6

/** Number of candidate slots in the ONNX model (n_tracks from manifest.json). */
private const val MODEL_TRACK_COUNT = 64

/** Tiles shown in the Speed Dial grid: 4 columns × 2 rows. */
private const val SPEED_DIAL_TILE_COUNT = 8

/** Columns in the Speed Dial grid. */
private const val SPEED_DIAL_COLUMNS = 4

/** Length of the auto-built queue behind a Speed Dial tile tap. */
private const val AUTO_QUEUE_LENGTH = 20

// Auto-queue scoring weights: preferred artist, preferred genre (Spotify imports
// only), same artist as the tapped song, history recency, unseen ("new") songs and
// locally available audio. Local tracks carry no genre, so the artist signal is the
// main genre proxy here.
private const val AUTO_QUEUE_PREFERRED_ARTIST_BOOST = 40
private const val AUTO_QUEUE_PREFERRED_GENRE_BOOST = 20
private const val AUTO_QUEUE_SAME_ARTIST_BOOST = 18
private const val AUTO_QUEUE_LISTENED_CEILING = 12
private const val AUTO_QUEUE_NEW_BOOST = 10
private const val AUTO_QUEUE_LOCAL_BOOST = 8
private const val AUTO_QUEUE_TIEBREAK_RANGE = 9

/**
 * Deterministically maps a string trackId to a model slot index [0, MODEL_TRACK_COUNT).
 * Uses hashCode to ensure stable assignment across app runs.
 * The model has 64 candidate slots (n_tracks=64) and this hash bucketing is a stable assignment.
 */
private fun trackIdToSlot(trackId: String): Int {
    return (trackId.hashCode() and 0x7fffffff) % MODEL_TRACK_COUNT
}

/**
 * Does this Home candidate entry match the user's listening preferences?
 *
 * Preference lists must already be normalized (trimmed + lowercased) — see
 * [com.cadence.app.config.normalizePreferences].
 *
 * YouTube-only history and playlists carry no genre metadata, so [poolArtistToGenre] is
 * usually empty; the preferred-ARTIST match through the entry's artist name then always
 * applies, and the genre match kicks in as soon as a genre source is supplied.
 */
private fun entryMatchesPreferences(
    entry: ListeningHistory.Entry,
    poolArtistToGenre: Map<String, String>,
    preferredArtists: List<String>,
    preferredGenres: List<String>
): Boolean {
    if (MetadataRecommender.isPreferredArtist(entry.artist, preferredArtists)) return true
    val genre = poolArtistToGenre[entry.artist ?: ""]
    return genre != null && preferredGenres.contains(genre)
}

/** Precomputed color palette for smart-mix tile backgrounds (resolved once, no Theme access). */
@Composable
private fun rememberSmartMixColors(): List<Color> {
    val colorScheme = MaterialTheme.colorScheme
    return remember(colorScheme) {
        listOf(
            colorScheme.primaryContainer,
            colorScheme.secondaryContainer,
            colorScheme.tertiaryContainer,
            colorScheme.surfaceVariant
        )
    }
}

@Composable
fun HomeScreen(
    app: CadenceApp,
    controller: PlaybackController,
    refreshSignal: Int,
    onRefresh: () -> Unit,
    onOpenQueue: () -> Unit = {},
    preferredGenres: List<String> = emptyList(),
    preferredArtists: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(false) }
    var recommendedTracks by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var inferenceError by remember { mutableStateOf<String?>(null) }

    // ── Home sections state ──────────────────────────────────────────
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var historyEntries by remember {
        mutableStateOf<List<ListeningHistory.Entry>>(emptyList())
    }
    // The "Liked" smart-mix tile is not a history slice: it shows the real
    // LikedSongsRepository contents. Blank track ids cannot resolve, so they are
    // dropped when the list is loaded.
    var likedEntries by remember {
        mutableStateOf<List<ListeningHistory.Entry>>(emptyList())
    }
    var sectionsLoading by remember { mutableStateOf(false) }

    // Recommended smart mix state (Spotify-based)
    var recommendedEntries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var recommendedLoading by remember { mutableStateOf(false) }

    // ── Discovery state ────────────────────────────────────────────────
    var discoverWeeklyList by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var dailyMix1List by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var dailyMix2List by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var newReleasesList by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var discoveryLoading by remember { mutableStateOf(false) }

    // ── Speed Dial state ───────────────────────────────────────────────
    // Local song universe: downloads + queue + history + playlists (deduped by id).
    var speedDialPool by remember { mutableStateOf<List<PlaylistSong>>(emptyList()) }
    var speedDialHistory by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var speedDialPreferredArtists by remember { mutableStateOf<List<String>>(emptyList()) }
    var speedDialPreferredGenres by remember { mutableStateOf<List<String>>(emptyList()) }

    // ── Temporarily hidden tracks (recommendation "not now" for 3 days) ──
    // Collected so a hide from any row removes it from every section immediately.
    val swipeScope = rememberCoroutineScope()
    val swipeMessage = remember { mutableStateOf<String?>(null) }
    var hiddenIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // Auto-dismiss the transient swipe feedback.
    LaunchedEffect(swipeMessage.value) {
        swipeMessage.value?.let {
            delay(2500)
            swipeMessage.value = null
        }
    }
    fun refreshHidden() {
        hiddenIds = runCatching { app.hiddenSongs.hiddenIds() }.getOrDefault(emptySet())
    }
    LaunchedEffect(Unit) { refreshHidden() }

    /** Hide a track from recommendations for 3 days (the swipe-left gesture). */
    fun hideEntry(entry: ListeningHistory.Entry) {
        val id = entry.trackId
        if (id.isBlank()) return
        swipeScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { app.hiddenSongs.hide(id) }
            }
            refreshHidden()
            swipeMessage.value = "Hidden from recommendations for 3 days"
        }
    }

    /** Like a track from a recommendation row (the swipe-right gesture). */
    fun likeEntry(entry: ListeningHistory.Entry) {
        val id = entry.trackId
        if (id.isBlank()) return
        swipeScope.launch {
            val nowLiked = withContext(Dispatchers.IO) {
                val already = runCatching { app.likedSongs.isLiked(id) }.getOrDefault(false)
                if (already) false
                else runCatching { app.likedSongs.toggle(id, entry.title ?: "Unknown", entry.artist ?: "Unknown", entry.thumbnailUrl) }.getOrDefault(false)
            }
            swipeMessage.value = if (nowLiked) "Liked \"${entry.title}\"" else "Already liked \"${entry.title}\""
        }
    }

    // Refresh just the "Liked" mix when the like set changes (queue swipe, player,
    // agent API), so a new like appears without reopening the screen.
    val likedIds by app.likedSongs.likedIds.collectAsState()
    LaunchedEffect(likedIds) {
        val liked = withContext(Dispatchers.IO) {
            runCatching { app.likedSongs.entries() }.getOrDefault(emptyList())
        }
        likedEntries = liked
            .filter { song -> song.id.isNotBlank() }
            .map { song ->
                ListeningHistory.Entry(
                    trackId = song.id,
                    completedMs = 0,
                    timestamp = song.timestamp,
                    title = song.title,
                    artist = song.artist,
                    thumbnailUrl = song.thumbnailUrl
                )
            }
    }

    // Load recommendations + home data. Keyed on the preference lists so a live
    // change in Settings (genre chips / artists) refreshes recommendations without
    // an app restart — the NavHost retains this screen across tab switches.
    LaunchedEffect(refreshSignal, preferredGenres, preferredArtists) {
        loading = true
        inferenceError = null
        sectionsLoading = true
        recommendedLoading = true

        // Spotify token lives in the same prefs blob (read here for the Spotify API).
        val prefs = context.getSharedPreferences("com.cadence.app.prefs", 0)

        // Genre seeds for new-song sourcing: most frequent local-catalog genres first,
        // then the user's saved genre chips. A failed/empty catalog read simply leaves
        // the artist-only fallback in place.
        val topGenres = withContext(Dispatchers.IO) {
            runCatching { topGenresFrom(app.genreCatalog.entries(), preferredGenres) }
                .getOrDefault(preferredGenres.take(5))
        }

        val ranker = app.rankerRunner
        val candidatePoolResult = withContext(Dispatchers.Default) {
            runCatching {
                // Build candidate pool from recent history + playlist songs (deduped by trackId)
                val recentEntries = app.history.recentEntries(50)
                val playlistSongs = playlists.flatMap { it.songs }

                // Wrap playlist songs as Entry objects
                val playlistEntries = playlistSongs.map { song ->
                    ListeningHistory.Entry(
                        trackId = song.id,
                        completedMs = 0,
                        timestamp = 0,
                        title = song.title,
                        artist = song.artist,
                        thumbnailUrl = song.thumbnailUrl
                    )
                }

                // Combine and deduplicate by trackId (keep the most recent entry if duplicate)
                val allEntries = (recentEntries + playlistEntries).distinctBy { it.trackId }

                // Drop aggregators / near-duplicates before the model ever sees them
                SongFilters.filterAndDeduplicate(
                    allEntries.filter { it.trackId.isNotEmpty() },
                    getTitle = { it.title ?: "" },
                    getArtist = { it.artist ?: "" },
                    getDuration = { 0 }
                )
            }
        }

        val result = withContext(Dispatchers.Default) {
            runCatching {
                // Map pool tracks to model slots (0..63) and take newest ~10 as seed
                val candidatePool = candidatePoolResult.getOrNull() ?: emptyList()
                // An empty pool is the only genuinely "no recommendations" case:
                // no listening history and no playlist songs.
                if (candidatePool.isEmpty()) return@runCatching emptyList<ListeningHistory.Entry>()

                val seedEntries = candidatePool.takeLast(10).distinctBy { it.trackId }
                val seedSlots = seedEntries.map { trackIdToSlot(it.trackId) }.toIntArray()
                val rankedSlots = ranker.topK(seedSlots, RECOMMENDATION_COUNT)
                val seedTrackIds = seedEntries.map { it.trackId }.toSet()

                // 1) Model-driven order: map the ranked slots back to real pool tracks.
                val modelPicks = mutableListOf<ListeningHistory.Entry>()
                if (rankedSlots.isNotEmpty()) {
                    // Group pool tracks by slot id
                    val tracksBySlot = candidatePool.groupBy { trackIdToSlot(it.trackId) }

                    // For each ranked slot, pick 1-2 distinct tracks:
                    // preference matches first, then non-seed tracks, then any track.
                    for (slot in rankedSlots) {
                        val slotTracks = tracksBySlot[slot] ?: emptyList()
                        if (slotTracks.isEmpty()) continue

                        // Pool entries (history + playlists) carry no genre metadata,
                        // so matching falls back to the preferred-artist name match.
                        val preferred = slotTracks.filter {
                            entryMatchesPreferences(
                                entry = it,
                                poolArtistToGenre = emptyMap(),
                                preferredArtists = preferredArtists,
                                preferredGenres = preferredGenres
                            )
                        }
                        // Prefer tracks not in seed set
                        val preferredNonSeed = preferred.filter { it.trackId !in seedTrackIds }
                        val nonSeed = slotTracks.filter { it.trackId !in seedTrackIds }
                        val available = when {
                            preferredNonSeed.isNotEmpty() -> preferredNonSeed
                            preferred.isNotEmpty() -> preferred
                            nonSeed.isNotEmpty() -> nonSeed
                            else -> slotTracks
                        }

                        // Take up to 2 tracks per slot to ensure diversity
                        val toTake = minOf(2, available.size)
                        modelPicks.addAll(available.take(toTake))

                        // Stop when we have enough recommendations (up to ~6-8)
                        if (modelPicks.size >= 8) break
                    }
                }

                // 2) Fill the remainder from the candidate pool: the model only
                // excludes its seed slots, so with a small pool every track can be a
                // seed and the ranked slots resolve to nothing. Filling keeps the
                // section populated from the very first distinct played track while
                // the model still leads whenever its slots match pool tracks.
                fillRecommendations(
                    modelPicks = modelPicks,
                    candidatePool = candidatePool,
                    seedTrackIds = seedTrackIds,
                    target = RECOMMENDATION_COUNT
                )
            }
        }

        loading = false
        if (result.isSuccess) {
            // Final safety net on the model-driven recommendation output
            recommendedTracks = SongFilters.filterAndDeduplicate(
                result.getOrNull() ?: emptyList(),
                getTitle = { it.title ?: "" },
                getArtist = { it.artist ?: "" },
                getDuration = { 0 }
            )
            // Also update recommendedEntries for backward compatibility with SmartMixTile
            recommendedEntries = recommendedTracks
        } else {
            recommendedTracks = emptyList()
            recommendedEntries = emptyList()
            val detail = result.exceptionOrNull()?.message
            inferenceError = detail?.ifEmpty { "Recommendation failed" } ?: "Recommendation failed"
        }

        // Load home sections in parallel (playlists, history, Spotify) with progressive rendering
        coroutineScope {
            val playlistsDeferred = async(Dispatchers.IO) {
                runCatching { app.playlistRepository.load() }.onSuccess { playlists = it }
            }
            val historyDeferred = async(Dispatchers.IO) {
                runCatching { app.history.recentEntries(20) }.onSuccess { historyEntries = it }
            }
            val likedDeferred = async(Dispatchers.IO) {
                runCatching {
                    // Re-read on every load so likes made elsewhere (queue swipe,
                    // player, agent API) are not shown stale until a relaunch.
                    app.likedSongs.sync()
                    app.likedSongs.entries()
                }.onSuccess { liked ->
                    likedEntries = liked
                        .filter { song -> song.id.isNotBlank() }
                        .map { song ->
                            ListeningHistory.Entry(
                                trackId = song.id,
                                completedMs = 0,
                                timestamp = song.timestamp,
                                title = song.title,
                                artist = song.artist,
                                thumbnailUrl = song.thumbnailUrl
                            )
                        }
                }
            }
            val spotifyDeferred = async(Dispatchers.IO) {
                try {
                    // Token lives in the SettingsStore JSON blob; refresh via PKCE when stale.
                    val token = SpotifyAuth.ensureAccessToken(prefs)

                    if (!token.isNullOrEmpty()) {
                        val spotifyApi = app.spotifyApi
                        val spotifyResolver = app.spotifyResolver

                        // Load liked tracks
                        val likedResult = runCatching { spotifyApi.likedTracks(token) }
                        val likedTracks = likedResult.getOrDefault(emptyList())

                        // Load playlist tracks
                        val playlistsResult = runCatching { spotifyApi.playlists(token) }
                        val playlistTracks = playlistsResult.getOrDefault(emptyList())
                            .flatMap { playlist ->
                                runCatching { spotifyApi.playlistTracks(token, playlist.id) }
                                    .getOrDefault(emptyList())
                            }

                        // Combine all tracks, dropping aggregators before recommendation
                        val allTracks = SongFilters.filterAggregators(
                            likedTracks + playlistTracks,
                            getTitle = { it.title }
                        )

                        if (allTracks.isNotEmpty()) {
                            // Build artist name -> artistId map from tracks
                            val libraryArtistsByName = allTracks.associateBy(
                                { it.artist },
                                { it.artistId ?: "unknown" }
                            )

                            // Get artist genres for all artist IDs
                            val artistIds = allTracks.mapNotNull { it.artistId }.toSet()
                            val artistGenresById = runCatching {
                                spotifyApi.artistGenres(token, artistIds)
                            }.getOrDefault(emptyMap())

                            // Build artistToGenre mapping
                            val recommender = MetadataRecommender()
                            val artistToGenre = recommender.artistToGenre(artistGenresById, libraryArtistsByName)

                            // Build history artists list (use snapshot of historyEntries from historyDeferred)
                            val historyArtists = historyEntries.mapNotNull { it.artist }

                            // Get genre weights and recommend (preference-aware)
                            val genreWeights = recommender.genreWeights(historyArtists, artistToGenre)

                            if (genreWeights.isNotEmpty() ||
                                preferredArtists.isNotEmpty() ||
                                preferredGenres.isNotEmpty()
                            ) {
                                val recommendedTracks = recommender.recommend(
                                    tracks = allTracks,
                                    historyArtists = historyArtists,
                                    artistToGenre = artistToGenre,
                                    preferredArtists = preferredArtists,
                                    preferredGenres = preferredGenres,
                                    limit = 10
                                )

                                // Convert to Entries with the same aggregator/dedupe rules
                                recommendedEntries = SongFilters.filterAndDeduplicate(
                                    recommender.mixEntries(recommendedTracks),
                                    getTitle = { it.title ?: "" },
                                    getArtist = { it.artist ?: "" },
                                    getDuration = { 0 }
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Fail gracefully - keep empty recommendedEntries
                } finally {
                    recommendedLoading = false
                }
            }
            awaitAll(playlistsDeferred, historyDeferred, spotifyDeferred, likedDeferred)
        }

        // ── Discovery data loading ──────────────────────────────────────
        discoveryLoading = true
        coroutineScope {
            // Local catalogue lookup only — no network, best-effort per track.
            val genreOf: (String, String) -> String? = { title, artist ->
                runCatching { app.genreCatalog.get(title, artist)?.genre }.getOrNull()
            }
            // Compute topArtists, playedPool, knownIds from history + playlists
            val playedPool = withContext(Dispatchers.IO) {
                val historyTracks = historyEntries.map { entry ->
                    DiscoveryTrack(
                        id = entry.trackId,
                        title = entry.title ?: "Unknown",
                        artist = entry.artist ?: "Unknown Artist",
                        thumbnailUrl = entry.thumbnailUrl,
                        isNew = false,
                        genre = genreOf(entry.title ?: "", entry.artist ?: "")
                    )
                }
                val playlistTracks = playlists.flatMap { playlist ->
                    playlist.songs.map { song ->
                        DiscoveryTrack(
                            id = song.id,
                            title = song.title,
                            artist = song.artist,
                            thumbnailUrl = song.thumbnailUrl,
                            isNew = false,
                            genre = genreOf(song.title, song.artist)
                        )
                    }
                }
                val dislikes = app.dislikedSongs::isDisliked
                (historyTracks + playlistTracks).distinctBy { it.id }
                    .filterNot { dislikes(it.title, it.artist) }
            }

            // topArtists: from history entries + playlist songs, counted by artist (blank ignored), most-played first, top 8
            val topArtists = withContext(Dispatchers.Default) {
                val allEntries = historyEntries + playlists.flatMap { it.songs }.map { song ->
                    ListeningHistory.Entry(
                        trackId = song.id,
                        completedMs = 0,
                        timestamp = 0,
                        title = song.title,
                        artist = song.artist,
                        thumbnailUrl = song.thumbnailUrl
                    )
                }
                allEntries
                    .mapNotNull { it.artist?.trim()?.takeIf { it.isNotBlank() } }
                    .groupBy { it }
                    .mapValues { (_, v) -> v.size }
                    .toList()
                    .sortedByDescending { it.second }
                    .take(8)
                    .map { it.first }
            }

            // knownIds: all history/playlist/queued ids (exclude set)
            // Temporarily hidden tracks ("not now" for 3 days) are excluded here too,
            // so they stop being recommended without being permanently disliked.
            val knownIds = withContext(Dispatchers.Default) {
                val historyIds = historyEntries.map { it.trackId }.filter { it.isNotBlank() }.toSet()
                val playlistIds = playlists.flatMap { it.songs }.map { it.id }.filter { it.isNotBlank() }.toSet()
                val queuedSongs = app.queueRepository.load()?.second ?: emptyList()
                val queuedIds = queuedSongs.map { it.id }.filter { it.isNotBlank() }.toSet()
                val hidden = runCatching { app.hiddenSongs.hiddenIds() }.getOrDefault(emptySet())
                historyIds + playlistIds + queuedIds + hidden
            }

            // Set the disliked predicate once per discovery loading cycle (idempotent)
            val isDisliked: (String, String) -> Boolean = app.dislikedSongs::isDisliked
            app.discoveryRepository.setDislikedPredicate(app.dislikedSongs::isDisliked)

            // Launch discovery calls in parallel with runCatching each
            val discoverWeeklyDeferred = async(Dispatchers.IO) {
                runCatching { app.discoveryRepository.discoverWeekly(playedPool, topGenres = topGenres) }
                    .onSuccess { list -> discoverWeeklyList = list.map { it.toEntry() } }
                    .onFailure { _ -> discoverWeeklyList = emptyList() }
            }
            val dailyMix1Deferred = async(Dispatchers.IO) {
                runCatching { app.discoveryRepository.dailyMix(0, playedPool, topGenres = topGenres) }
                    .onSuccess { list -> dailyMix1List = list.map { it.toEntry() } }
                    .onFailure { _ -> dailyMix1List = emptyList() }
            }
            val dailyMix2Deferred = async(Dispatchers.IO) {
                runCatching { app.discoveryRepository.dailyMix(1, playedPool, topGenres = topGenres) }
                    .onSuccess { list -> dailyMix2List = list.map { it.toEntry() } }
                    .onFailure { _ -> dailyMix2List = emptyList() }
            }
            val recommendedNewDeferred = async(Dispatchers.IO) {
                runCatching {
                    app.discoveryRepository.newFromTopArtists(topArtists, preferredArtists, knownIds, 6, topGenres)
                }.getOrDefault(emptyList())
            }
            val newReleasesDeferred = async(Dispatchers.IO) {
                runCatching { app.discoveryRepository.newReleases(topArtists, preferredArtists, knownIds, 10, topGenres) }
                    .onSuccess { list -> newReleasesList = list.map { it.toEntry() }.filterNot { isDisliked(it.title ?: "", it.artist ?: "") } }
                    .onFailure { _ -> newReleasesList = emptyList() }
            }

            awaitAll(
                discoverWeeklyDeferred,
                dailyMix1Deferred,
                dailyMix2Deferred,
                recommendedNewDeferred,
                newReleasesDeferred
            )

            // 60/40 mix for Recommended for You: newTracks = recommendedNew (isNew=true),
            // playedTracks = existing model-driven picks mapped to DiscoveryTrack
            val recommendedNew = recommendedNewDeferred.await()
            val playedTracks = withContext(Dispatchers.IO) {
                recommendedTracks.map { entry ->
                    DiscoveryTrack(
                        id = entry.trackId,
                        title = entry.title ?: "Unknown",
                        artist = entry.artist ?: "Unknown Artist",
                        thumbnailUrl = entry.thumbnailUrl,
                        isNew = false,
                        genre = genreOf(entry.title ?: "", entry.artist ?: "")
                    )
                }
            }
            val newTracks = recommendedNew
            val seed = refreshSignal.toLong()
            val mixed = withContext(Dispatchers.Default) {
                app.discoveryRepository.mix(newTracks, playedTracks, newPercent = 40, count = 6, seed = seed)
            }
            // Final safety net: drop aggregators and near-duplicates from the
            // rendered Recommended list even if they came from a cached mix.
            recommendedTracks = SongFilters.filterAndDeduplicate(
                mixed.map { it.toEntry() }.filterNot { isDisliked(it.title ?: "", it.artist ?: "") },
                getTitle = { it.title ?: "" },
                getArtist = { it.artist ?: "" },
                getDuration = { 0 }
            )
            recommendedEntries = recommendedTracks

            discoveryLoading = false
        }

        // ── Speed Dial source pool: the local song universe ──────────
        // Built after the sections load so downloads, the persisted queue, the
        // history snapshot and every playlist song are all available.
        val pool = withContext(Dispatchers.IO) {
            runCatching {
                buildLocalSongPool(
                    downloads = app.downloadRepository.load(),
                    queuedSongs = app.queueRepository.load()?.second ?: emptyList(),
                    historyEntries = historyEntries,
                    playlistSongs = playlists.flatMap { it.songs },
                    localPathOf = { id -> app.downloadRepository.localPath(id) },
                    thumbnails = app.thumbnailCache.entries()
                )
            }.getOrDefault(emptyList())
        }
        speedDialPool = pool
        speedDialHistory = historyEntries
        speedDialPreferredArtists = preferredArtists
        speedDialPreferredGenres = preferredGenres

        sectionsLoading = false
    }

    // ── Precomputed values (read once, pass plain values down) ─────────
    val smartMixColors = rememberSmartMixColors()

    // Best sighting per song id, snapshotted off the main thread (once per pool
    // rebuild) so tiles fall back to cached art instead of a file read per row.
    val speedDialThumbnails by produceState<Map<String, String>>(emptyMap(), speedDialPool) {
        value = withContext(Dispatchers.IO) {
            runCatching { app.thumbnailCache.entries() }.getOrDefault(emptyMap())
        }
    }

    // Stable callbacks to avoid recomposition on every scroll
    val onRefreshCallback = rememberUpdatedState(onRefresh)

    // Shared IO scope for play callbacks (avoids leaks on rotation)
    val playScope = rememberCoroutineScope()

    // playEntryListCallback - handles Spotify track resolution
    // Also enqueues the entries so they become the queue immediately
    val playEntryListCallback = remember(controller) {
        { entries: List<ListeningHistory.Entry> ->
            if (entries.isEmpty()) return@remember
            playScope.launch(Dispatchers.IO) {
                // Filter unplayable rows once and resolve Spotify entries to
                // YouTube video ids up front, so ONE list feeds both the queue
                // repo and the player (same order, same count).
                val resolved = entries.filter { it.trackId.isNotBlank() }.mapNotNull { entry ->
                    if (entry.trackId.startsWith("spotify:")) {
                        val videoId = app.spotifyResolver.resolveVideoId(entry.title ?: "", entry.artist ?: "")
                        videoId?.let { entry.copy(trackId = it) }
                    } else entry
                }
                if (resolved.isEmpty()) return@launch
                val queuedSongs = resolved.map { entry ->
                    QueuedSong(
                        id = entry.trackId,
                        title = entry.title ?: "Unknown",
                        artist = entry.artist ?: "Unknown Artist",
                        durationMs = 0,
                        localUri = null,
                        needsResolution = true,
                        source = "youtube"
                    )
                }
                app.queueRepository.replaceAll(queuedSongs, 0, 0L)

                val mediaItems = resolved.map { entry ->
                    val meta = MediaMetadata.Builder()
                        .setTitle(entry.title ?: "Unknown")
                        .setArtist(entry.artist ?: "Unknown Artist")

                    MediaItem.Builder()
                        .setUri(android.net.Uri.parse("app://${entry.trackId}"))
                        // The service records history from the mediaId: without it,
                        // plays land as history rows with trackId "" (which break
                        // the smart mixes and Recently Played keys).
                        .setMediaId(entry.trackId)
                        .setMediaMetadata(meta.build())
                        .build()
                }

                // MediaController methods MUST be called on main thread
                withContext(Dispatchers.Main) {
                    controller.controller?.setMediaItems(mediaItems)
                    controller.controller?.prepare()
                    controller.controller?.play()
                }
            }
        }
    }

    // playPlaylistSongsCallback - handles Spotify track resolution
    // Also enqueues the playlist songs so they become the queue immediately
    val playPlaylistSongsCallback = remember(controller) {
        { songs: List<PlaylistSong>, originPlaylist: String? ->
            if (songs.isEmpty()) return@remember
            playScope.launch(Dispatchers.IO) {
                // Filter unplayable rows once and resolve Spotify songs to
                // YouTube video ids up front, so ONE list feeds both the queue
                // repo and the player (same order, same count).
                val playable = songs.filter { it.id.isNotBlank() }.mapNotNull { song ->
                    if (song.source == "spotify") {
                        val videoId = app.spotifyResolver.resolveVideoId(song.title, song.artist)
                        videoId?.let { song.copy(id = it, source = "youtube") }
                    } else song
                }
                if (playable.isEmpty()) return@launch
                app.queueRepository.replaceAll(
                    playable.map { song ->
                        QueuedSong(
                            id = song.id,
                            title = song.title,
                            artist = song.artist,
                            durationMs = song.durationMs,
                            localUri = song.localUri,
                            // An online track (no local file) is exactly the one that needs resolving.
                            needsResolution = song.localUri == null,
                            source = song.source,
                            playlistName = originPlaylist
                        )
                    },
                    0,
                    0L
                )

                val mediaItems = playable.map { song ->
                    val uri: android.net.Uri = if (song.localUri != null) {
                        android.net.Uri.fromFile(File(song.localUri!!))
                    } else {
                        android.net.Uri.parse("app://${song.id}")
                    }

                    val meta = MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist)
                    song.thumbnailUrl?.let { url -> meta.setArtworkUri(android.net.Uri.parse(url)) }
                    originPlaylist?.takeIf { it.isNotBlank() }?.let { meta.setAlbumTitle(it) }
                    MediaItem.Builder().setUri(uri).setMediaId(song.id).setMediaMetadata(meta.build()).build()
                }

                // MediaController methods MUST be called on main thread
                withContext(Dispatchers.Main) {
                    controller.controller?.setMediaItems(mediaItems)
                    controller.controller?.prepare()
                    controller.controller?.play()
                }
            }
        }
    }

    // Speed Dial tap: build an auto-created queue (~20 songs) around the tapped
    // song and play it through the playlist-song wrapper, which already carries
    // source + localUri so downloaded songs play from their local file.
    val onSpeedDialSongPlay = remember(controller) {
        { song: PlaylistSong ->
            playScope.launch {
                // Missing network → downloads only, so the queue still plays.
                val online = runCatching { isOnline(context) }.getOrDefault(true)
                val queue = withContext(Dispatchers.Default) {
                    buildAutoQueue(
                        tapped = song,
                        pool = speedDialPool,
                        preferredArtists = speedDialPreferredArtists,
                        preferredGenres = speedDialPreferredGenres,
                        historyEntries = speedDialHistory,
                        online = online
                    )
                }
                playPlaylistSongsCallback(queue, null)
            }
        }
    }

    // Register stateful actions for the agent HTTP API (all callbacks now in scope).
    // rememberUpdatedState keeps the lambdas from capturing the initial empty lists.
    val agentRecommended by rememberUpdatedState(recommendedEntries)
    val agentPool by rememberUpdatedState(speedDialPool)
    DisposableEffect(Unit) {
        com.cadence.app.agent.AgentRuntime.registerUi(
            com.cadence.app.agent.AgentRuntime.AgentUi(
                refreshRecommended = { onRefreshCallback.value() },
                playRecommended = { playEntryListCallback(agentRecommended) },
                playSpeedDial = {
                    agentPool.firstOrNull()?.let { onSpeedDialSongPlay(it) }
                }
            )
        )
        onDispose {
            com.cadence.app.agent.AgentRuntime.unregisterUi(
                com.cadence.app.agent.AgentRuntime.AgentUi(
                    refreshRecommended = {},
                    playRecommended = {},
                    playSpeedDial = {}
                )
            )
        }
    }

    // ── UI ───────────────────────────────────────────────────────────

    Box(modifier = modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Recommended header
        item {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Recommended for you", style = MaterialTheme.typography.titleMedium,
                      modifier = Modifier.weight(1f))
                IconButton(onClick = onRefreshCallback.value, enabled = !loading) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh recommendations",
                          tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        // Recommendation loading indicator
        if (loading && !sectionsLoading) {
            item {
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(12.dp))
                    Text("Generating recommendations…",
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            inferenceError?.let { msg ->
                item { RecommendationErrorCard(msg) }
            }
            if (recommendedTracks.isEmpty() && inferenceError == null) {
                item {
                    Text("Play a few tracks to get recommendations",
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                items(recommendedTracks.filterNot { it.trackId in hiddenIds }, key = { entry -> "rec_${entry.trackId}" }) { entry ->
                    RecentPlayedRow(entry = entry,
                        onClick = { playEntryListCallback(listOf(entry)) },
                        onLike = { likeEntry(it) },
                        onHide = { hideEntry(it) },
                        app = app,
                        controller = controller,
                        onOpenQueue = onOpenQueue,
                        onNotice = { swipeMessage.value = it })
                }
            }
        }

        // ═══ SECTION: New from your artists ═══════════════════════════════
        if (newReleasesList.isNotEmpty()) {
            item {
                Text("New from your artists", style = MaterialTheme.typography.titleSmall,
                      modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)
                ) {
                    items(newReleasesList, key = { entry -> "newrelease_${entry.trackId}" }) { entry ->
                        RecentPlayedRow(entry = entry,
                            onClick = { playEntryListCallback(listOf(entry)) },
                            app = app,
                            controller = controller,
                            onOpenQueue = onOpenQueue,
                            onNotice = { swipeMessage.value = it })
                    }
                }
            }
        }

        // ═══ SECTION 1 – Your Playlists & Smart Mixes ═══════════════════
        item {
            Text("Your Playlists & Smart Mixes", style = MaterialTheme.typography.titleSmall,
                  modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 4.dp)
            ) {
                // Five static smart-mix tiles with stable keys (added "recommended")
                item(key = "mix_recommended") {
                    if (recommendedEntries.isNotEmpty()) {
                        SmartMixTile(
                            mixId = "recommended", name = "Recommended for You", idx = 0,
                            colors = smartMixColors,
                            history = recommendedEntries,
                            onClick = { playEntryListCallback(recommendedEntries) }
                        )
                    }
                }
                item(key = "mix_discover_weekly") {
                    if (discoverWeeklyList.isNotEmpty()) {
                        SmartMixTile(
                            mixId = "discover_weekly", name = "Discover Weekly", idx = 1,
                            colors = smartMixColors,
                            history = discoverWeeklyList,
                            onClick = { playEntryListCallback(discoverWeeklyList) }
                        )
                    }
                }
                item(key = "mix_daily_mix_1") {
                    if (dailyMix1List.isNotEmpty()) {
                        SmartMixTile(
                            mixId = "daily_mix_1", name = "Daily Mix 1", idx = 2,
                            colors = smartMixColors,
                            history = dailyMix1List,
                            onClick = { playEntryListCallback(dailyMix1List) }
                        )
                    }
                }
                item(key = "mix_daily_mix_2") {
                    if (dailyMix2List.isNotEmpty()) {
                        SmartMixTile(
                            mixId = "daily_mix_2", name = "Daily Mix 2", idx = 3,
                            colors = smartMixColors,
                            history = dailyMix2List,
                            onClick = { playEntryListCallback(dailyMix2List) }
                        )
                    }
                }
                item(key = "mix_liked") {
                    // "Liked" is the LikedSongsRepository, not a history slice: the
                    // tile and click-play both use the real liked entries (blank
                    // ids already dropped at load, filtered again before playing).
                    SmartMixTile(
                        mixId = "liked", name = "Liked", idx = 4,
                        colors = smartMixColors,
                        history = likedEntries,
                        onClick = {
                            playEntryListCallback(likedEntries.filter { it.trackId.isNotBlank() })
                        }
                    )
                }

                // User-playlist tiles with stable keys
                items(playlists, key = { p -> "playlist_${p.id}" }) { p ->
                    PlaylistCoverTile(playlist = p, onClick = { playPlaylistSongsCallback(p.songs, p.name) })
                }
            }
        }

        // Empty-history notice
        if (historyEntries.isEmpty() && playlists.isEmpty()) {
            item {
                Text("Play a few tracks first to power up your Smart Mixes",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // ═══ SECTION 2 – Speed Dial ════════════════════════════════════
        item {
            Text("Speed Dial", style = MaterialTheme.typography.titleSmall,
                  modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Speed Dial grid: 4 columns × 2 rows of random local songs; silent when
        // the local universe (downloads + queue + history + playlists) is empty.
        if (speedDialPool.isNotEmpty()) {
            item(key = "speed_dial_grid") {
                // Redraw only when the pool identity changes, never per recomposition.
                val tiles = remember(speedDialPool) { pickSpeedDialTiles(speedDialPool) }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    tiles.chunked(SPEED_DIAL_COLUMNS).forEach { rowSongs ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowSongs.forEach { song ->
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.Center
                                ) {
                                    SpeedDialSongTile(
                                        song = song,
                                        thumbnails = speedDialThumbnails,
                                        onClick = { onSpeedDialSongPlay(song) },
                                        app = app,
                                        controller = controller,
                                        onOpenQueue = onOpenQueue,
                                        onNotice = { swipeMessage.value = it }
                                    )
                                }
                            }
                            // Keep the tile width identical on a short last row.
                            repeat(SPEED_DIAL_COLUMNS - rowSongs.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // ═══ SECTION 3 – Recently Played ═══════════════════════════════
        item {
            Text("Recently Played", style = MaterialTheme.typography.titleSmall,
                  modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (historyEntries.isEmpty()) {
            item {
                Text("Nothing yet — start listening",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(historyEntries.take(8).filterNot { it.trackId in hiddenIds },
                    key = { e -> "history_${e.trackId}_${e.timestamp}" }) { entry ->
                RecentPlayedRow(entry = entry,
                    onClick = { playEntryListCallback(listOf(entry)) },
                    onLike = { likeEntry(it) },
                    onHide = { hideEntry(it) },
                    app = app,
                    controller = controller,
                    onOpenQueue = onOpenQueue,
                    onNotice = { swipeMessage.value = it })
            }
        }
    }

    // Transient feedback (liked / hidden for 3 days, song actions).
    swipeMessage.value?.let { message ->
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Snackbar(modifier = Modifier.padding(16.dp)) { Text(message) }
        }
    }
    }
}

@Composable
private fun RecommendationErrorCard(message: String) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(),
                 colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Recommendation failed", style = MaterialTheme.typography.titleSmall,
                 color = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.height(4.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium,
                 color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

// ── Section composables ────────────────────────────────────────────

@Composable
private fun SmartMixTile(
    mixId: String, name: String, idx: Int,
    colors: List<Color>,
    history: List<ListeningHistory.Entry>, onClick: () -> Unit
) {
    // The tile's [history] is the source list for its own mix, so it is also the
    // argument for the mixes that are not history slices: "liked" receives the real
    // liked entries and "recommended" the recommended ones (see [entriesForMix]).
    val subset = entriesForMix(mixId, history, liked = history, recommended = history)
    val thumbnailUrl = subset.firstOrNull()?.thumbnailUrl
    val bgColor = colors[idx % colors.size]

    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.size(width = 170.dp, height = 170.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp),
               verticalArrangement = Arrangement.SpaceBetween) {
            Box(modifier = Modifier.size(56.dp)
                    .background(bgColor, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                thumbnailUrl?.let { url ->
                    AsyncImage(
                        model = url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))
                    )
                }
                // No icon placeholder — plain colored tile when no image
            }
            Text(name, style = MaterialTheme.typography.bodyMedium,
                 fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                 maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (subset.isNotEmpty()) "${subset.size} tracks" else "",
                 style = MaterialTheme.typography.labelSmall,
                 color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlaylistCoverTile(playlist: Playlist, onClick: () -> Unit) {
    val coverUrl = playlist.coverUri
        ?: playlist.songs.firstNotNullOfOrNull { it.thumbnailUrl }
    val hasImage = !coverUrl.isNullOrBlank()

    ElevatedCard(onClick = onClick,
                 modifier = Modifier.width(140.dp).height(170.dp),
                 shape = RoundedCornerShape(12.dp),
                 colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                if (hasImage) {
                    AsyncImage(
                        model = coverUrl!!,
                        contentDescription = "${playlist.name} cover",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    // Plain colored tile (surfaceVariant) — no icon
                    Box(modifier = Modifier.fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)))
                }
            }
            Text(playlist.name, style = MaterialTheme.typography.bodySmall,
                 fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                 maxLines = 2, overflow = TextOverflow.Ellipsis,
                 modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
        }
    }
}

/**
 * One Speed Dial cell: a ~64dp circular thumbnail with the song title below it.
 * Drawn from the local song universe ([PlaylistSong]), so downloaded songs carry
 * their local file path and the tile works offline.
 *
 * Artwork falls back through the cache snapshot [thumbnails] and then to the
 * URL derivable from the song's YouTube id — a null result keeps the plain
 * colored circle (Spotify ids, `app://…` ids, local ids).
 */
@Composable
private fun SpeedDialSongTile(
    song: PlaylistSong,
    thumbnails: Map<String, String> = emptyMap(),
    onClick: () -> Unit,
    app: CadenceApp? = null,
    controller: PlaybackController? = null,
    onOpenQueue: () -> Unit = {},
    onNotice: (String) -> Unit = {}
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .then(
                    if (app != null) {
                        Modifier.combinedClickable(onClick = onClick, onLongClick = { menuExpanded = true })
                    } else Modifier.clickable(onClick = onClick)
                )
                .fillMaxWidth()
        ) {
            Box(modifier = Modifier.size(64.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                val artworkUrl = Artwork.resolve(song.id, song.thumbnailUrl) { id -> thumbnails[id] }
                artworkUrl?.let { url ->
                    AsyncImage(
                        model = url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(64.dp).clip(CircleShape)
                    )
                }
                // No icon placeholder — plain colored circle when no image
            }
            Spacer(Modifier.height(4.dp))
            Text(song.title, style = MaterialTheme.typography.labelSmall,
                 maxLines = 1, overflow = TextOverflow.Ellipsis,
                 modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
        app?.let { cadenceApp ->
            SongActionsMenu(
                expanded = menuExpanded,
                onDismiss = { menuExpanded = false },
                song = song,
                app = cadenceApp,
                controller = controller,
                onOpenQueue = onOpenQueue,
                onNotice = onNotice
            )
        }
    }
}

@Composable
private fun RecentPlayedRow(
    entry: ListeningHistory.Entry,
    onClick: () -> Unit,
    onLike: ((ListeningHistory.Entry) -> Unit)? = null,
    /** Swipe right-to-left: hide from recommendations for a few days. */
    onHide: ((ListeningHistory.Entry) -> Unit)? = null,
    /** When present, long-pressing the row opens the shared song actions menu. */
    app: CadenceApp? = null,
    controller: PlaybackController? = null,
    onOpenQueue: () -> Unit = {},
    onNotice: (String) -> Unit = {}
) {
    var menuExpanded by remember { mutableStateOf(false) }
    // Swipes are only offered where a row actually supports an action; a row with
    // no callbacks ("New from your artists") must stay a plain tappable card,
    // otherwise the reveal animation promises a like/hide that does nothing.
    val swipeEnabled = onLike != null || onHide != null
    var swipeOffset by remember { mutableFloatStateOf(0f) }
    val thresholdPx = with(LocalDensity.current) { 64.dp.toPx() }
    val progress = (kotlin.math.abs(swipeOffset) / thresholdPx).coerceIn(0f, 1f)

    Box(modifier = Modifier.fillMaxWidth()) {
        // Revealed background: like on the left, hide-for-3-days on the right.
        if (swipeEnabled && swipeOffset != 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (swipeOffset > 0f) {
                        Icon(
                            Icons.Default.Favorite,
                            contentDescription = "Like",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size((20 + 10 * progress).dp).alpha(progress)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (swipeOffset < 0f) {
                        Icon(
                            Icons.Default.DateRange,
                            contentDescription = "Hide for 3 days",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size((20 + 10 * progress).dp).alpha(progress)
                        )
                    }
                }
            }
        }

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = swipeOffset }
                .then(
                    if (app != null) {
                        Modifier.combinedClickable(
                            onClick = onClick,
                            onLongClick = { menuExpanded = true }
                        )
                    } else Modifier.clickable(onClick = onClick)
                )
                .then(
                    if (swipeEnabled) {
                        Modifier.pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { swipeOffset = 0f },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    swipeOffset = (swipeOffset + dragAmount).coerceIn(-thresholdPx * 2f, thresholdPx * 2f)
                                },
                                onDragEnd = {
                                    when {
                                        swipeOffset < -thresholdPx -> onHide?.invoke(entry)
                                        swipeOffset > thresholdPx -> onLike?.invoke(entry)
                                    }
                                    swipeOffset = 0f
                                },
                                onDragCancel = { swipeOffset = 0f }
                            )
                        }
                    } else Modifier
                )
        ) {
        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                entry.thumbnailUrl?.let { url ->
                    AsyncImage(
                        model = url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    )
                }
                // No icon placeholder — plain colored square when no image
            }
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.title ?: "Untitled Track",
                     style = MaterialTheme.typography.bodyMedium,
                     fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(entry.artist ?: "Unknown Artist",
                     style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.onSurfaceVariant,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.size(8.dp))
            Icon(Icons.Default.PlayArrow,
                 contentDescription = "Play ${entry.title ?: "Track"}",
                 tint = MaterialTheme.colorScheme.primary,
                 modifier = Modifier.size(20.dp))
        }
        }
        app?.let { cadenceApp ->
            SongActionsMenu(
                expanded = menuExpanded,
                onDismiss = { menuExpanded = false },
                song = playlistSongFromEntry(entry),
                app = cadenceApp,
                controller = controller,
                onOpenQueue = onOpenQueue,
                onNotice = onNotice
            )
        }
    }
}

// ── Recommendation fill ───────────────────────────────────────────────

/**
 * Combine the model-ranked picks with a deterministic fill from [candidatePool] so the
 * "Recommended for you" section is populated even when the model cannot rank anything.
 *
 * The ranker excludes its seed slots from the output, and the seed set is the tail of the
 * candidate pool — so with a small pool every track is a seed and every ranked slot maps
 * back to nothing. The model still leads here whenever its slots resolve to pool tracks;
 * the fill only covers the remaining slots up to [target]:
 *  1. pool tracks that are not seeds, in pool order (recency: history is newest-first),
 *  2. then seed tracks, in pool order.
 */
internal fun fillRecommendations(
    modelPicks: List<ListeningHistory.Entry>,
    candidatePool: List<ListeningHistory.Entry>,
    seedTrackIds: Set<String>,
    target: Int
): List<ListeningHistory.Entry> {
    val chosenIds = LinkedHashSet<String>()
    val out = ArrayList<ListeningHistory.Entry>(maxOf(target, modelPicks.size))

    fun add(entry: ListeningHistory.Entry) {
        if (entry.trackId !in chosenIds) {
            chosenIds.add(entry.trackId)
            out.add(entry)
        }
    }

    modelPicks.forEach(::add)
    if (out.size >= target) return out

    val nonSeeds = candidatePool.filter { it.trackId !in seedTrackIds && it.trackId !in chosenIds }
    val seeds = candidatePool.filter { it.trackId in seedTrackIds && it.trackId !in chosenIds }
    for (entry in nonSeeds + seeds) {
        if (out.size >= target) break
        add(entry)
    }
    return out
}

// ── Speed Dial: local song universe + auto-built queue ────────────────

/** Metadata richness of a pool song: local file, then genre, then artwork. */
private fun localSongRank(song: PlaylistSong): Int {
    var rank = 0
    if (!song.localUri.isNullOrBlank()) rank += 4
    if (!song.genre.isNullOrBlank()) rank += 2
    if (!song.thumbnailUrl.isNullOrBlank()) rank += 1
    return rank
}

/** Lowercased, trimmed artist name used for grouping and same-artist comparisons. */
private fun artistKey(artist: String?): String = (artist ?: "").trim().lowercase()

/**
 * The local song universe behind Speed Dial: downloaded songs, queued songs, history
 * entries and every playlist song, deduped by id.
 *
 * Songs are returned with local files first (then artwork, then the rest) so tiles and
 * auto-built queues keep working without connectivity. When two sources describe the
 * same track, the richer record wins; ties keep the first source (downloads) so the
 * result is deterministic.
 *
 * @param localPathOf Resolves a track id to its on-disk audio file, or null when absent.
 */
internal fun buildLocalSongPool(
    downloads: List<DownloadedSong>,
    queuedSongs: List<QueuedSong>,
    historyEntries: List<ListeningHistory.Entry>,
    playlistSongs: List<PlaylistSong>,
    localPathOf: (String) -> String?,
    thumbnails: Map<String, String> = emptyMap()
): List<PlaylistSong> {
    val best = LinkedHashMap<String, Pair<PlaylistSong, Int>>()

    fun offer(song: PlaylistSong) {
        if (song.id.isEmpty()) return
        val rank = localSongRank(song)
        val current = best[song.id]
        if (current == null || rank > current.second) best[song.id] = song to rank
    }

    // Downloads first: they own the local file, so their tile and queue never
    // need the network.
    downloads.forEach { downloaded ->
        offer(
            PlaylistSong(
                id = downloaded.id,
                title = downloaded.title,
                artist = downloaded.artist,
                thumbnailUrl = downloaded.thumbnailUrl ?: thumbnails[downloaded.id],
                durationMs = 0,
                localUri = localPathOf(downloaded.id),
                genre = null,
                source = "youtube"
            )
        )
    }
    queuedSongs.forEach { queued ->
        val local = queued.localUri?.takeIf { it.isNotBlank() } ?: localPathOf(queued.id)
        offer(
            PlaylistSong(
                id = queued.id,
                title = queued.title,
                artist = queued.artist,
                thumbnailUrl = queued.thumbnailUrl ?: thumbnails[queued.id],
                durationMs = queued.durationMs,
                localUri = local,
                genre = null,
                source = queued.source
            )
        )
    }
    historyEntries.forEach { entry ->
        offer(
            PlaylistSong(
                id = entry.trackId,
                title = entry.title ?: "Unknown",
                artist = entry.artist ?: "Unknown Artist",
                thumbnailUrl = entry.thumbnailUrl ?: thumbnails[entry.trackId],
                durationMs = 0,
                localUri = localPathOf(entry.trackId),
                genre = null,
                source = "youtube"
            )
        )
    }
    playlistSongs.forEach { song ->
        offer(
            song.copy(
                localUri = song.localUri?.takeIf { it.isNotBlank() } ?: localPathOf(song.id)
            )
        )
    }

    val pool = best.values
        .sortedWith(
            compareByDescending<Pair<PlaylistSong, Int>> { it.second }
                .thenBy { it.first.title }
                .thenBy { it.first.id }
        )
        .map { it.first }
    // Apply global duration cap and near-duplicate title dedupe
    return SongFilters.filterAndDeduplicate(
        pool,
        getTitle = { it.title },
        getArtist = { it.artist },
        getDuration = { it.durationMs }
    )
}

/**
 * Draw [count] unique random songs for the Speed Dial grid.
 *
 * Songs with artwork or a local file are preferred (they render and play offline); the
 * draw falls back to the whole pool when the preferred part is smaller than [count].
 */
internal fun pickSpeedDialTiles(
    pool: List<PlaylistSong>,
    count: Int = SPEED_DIAL_TILE_COUNT
): List<PlaylistSong> {
    if (pool.isEmpty()) return emptyList()
    val preferred = pool.filter { !it.localUri.isNullOrBlank() || !it.thumbnailUrl.isNullOrBlank() }
    val from = if (preferred.size >= count) preferred else pool
    return from.distinctBy { it.id }.shuffled().take(count)
}

/** Score of one candidate for the auto-built queue behind a tapped song. */
private fun autoQueueScore(
    song: PlaylistSong,
    tappedArtistKey: String?,
    preferredArtists: List<String>,
    preferredGenres: List<String>,
    historyRank: Map<String, Int>,
    tiebreak: Int
): Int {
    var score = 0
    if (MetadataRecommender.isPreferredArtist(song.artist, preferredArtists)) {
        score += AUTO_QUEUE_PREFERRED_ARTIST_BOOST
    }
    val genre = song.genre
    if (!genre.isNullOrBlank() && preferredGenres.any { it.equals(genre, ignoreCase = true) }) {
        score += AUTO_QUEUE_PREFERRED_GENRE_BOOST
    }
    if (tappedArtistKey != null && tappedArtistKey.isNotEmpty() && artistKey(song.artist) == tappedArtistKey) {
        score += AUTO_QUEUE_SAME_ARTIST_BOOST
    }
    // "Already listened" tracks are ranked by history recency; unseen songs keep a
    // flat bonus so the queue mixes familiar and new material.
    val rank = historyRank[song.id]
    score += if (rank != null) {
        (AUTO_QUEUE_LISTENED_CEILING - minOf(rank, AUTO_QUEUE_LISTENED_CEILING)).coerceAtLeast(1)
    } else {
        AUTO_QUEUE_NEW_BOOST
    }
    // Local songs first whenever they are available.
    if (!song.localUri.isNullOrBlank()) score += AUTO_QUEUE_LOCAL_BOOST
    return score + tiebreak
}

/** Stable per-tap tiebreak so equal scores still vary between taps (deterministic per tap). */
private fun autoQueueTiebreak(trackId: String, tappedId: String): Int =
    kotlin.math.abs((trackId + "\u0000" + tappedId).hashCode()) % AUTO_QUEUE_TIEBREAK_RANGE

/**
 * Build the ~[limit]-song queue played when a Speed Dial tile is tapped.
 *
 * The tapped song always leads. The rest is a preference-boosted, artist-diversified
 * ordering of the pool (minus duplicates): preferred artists and genres first, then
 * same-artist and recency signals, with the per-artist round-robin preventing
 * same-artist runs.
 *
 * Offline ([online] false) the queue only contains songs whose audio file exists
 * locally, so playback never needs the resolver.
 */
internal fun buildAutoQueue(
    tapped: PlaylistSong,
    pool: List<PlaylistSong>,
    preferredArtists: List<String>,
    preferredGenres: List<String>,
    historyEntries: List<ListeningHistory.Entry>,
    online: Boolean,
    limit: Int = AUTO_QUEUE_LENGTH
): List<PlaylistSong> {
    // Apply global duration cap and near-duplicate title dedupe
    val filteredPool = SongFilters.filterAndDeduplicate(
        pool,
        getTitle = { it.title },
        getArtist = { it.artist },
        getDuration = { it.durationMs }
    )
    val localPool = filteredPool.filter { !it.localUri.isNullOrBlank() }
    // Offline with local songs available → downloads only. Offline with nothing
    // local, or online → the whole pool.
    val base = if (!online && localPool.isNotEmpty()) localPool else pool
    val candidates = base
        .filter { it.id != tapped.id }
        .distinctBy { it.id }
    if (candidates.isEmpty()) return listOf(tapped)

    val historyRank = HashMap<String, Int>()
    historyEntries.forEachIndexed { index, entry ->
        if (entry.trackId !in historyRank) historyRank[entry.trackId] = index
    }
    val tappedArtist = artistKey(tapped.artist)

    val scored = candidates
        .map { song ->
            song to autoQueueScore(
                song = song,
                tappedArtistKey = tappedArtist,
                preferredArtists = preferredArtists,
                preferredGenres = preferredGenres,
                historyRank = historyRank,
                tiebreak = autoQueueTiebreak(song.id, tapped.id)
            )
        }
        .sortedWith(compareByDescending<Pair<PlaylistSong, Int>> { it.second }.thenBy { it.first.id })

    // Bucket by artist, best score first, then take the best head whose artist
    // differs from the previous pick (falling back to any head) so runs of the
    // same artist are avoided while the preference order is preserved.
    val buckets = LinkedHashMap<String, ArrayDeque<PlaylistSong>>()
    scored.forEach { (song, _) ->
        buckets.getOrPut(artistKey(song.artist)) { ArrayDeque() }.addLast(song)
    }

    val out = ArrayList<PlaylistSong>(limit)
    var lastArtist: String? = null
    while (out.size < limit - 1) {
        val ready = buckets.values.filter { it.isNotEmpty() }
        if (ready.isEmpty()) break
        val bucket = ready.firstOrNull { artistKey(it.first().artist) != lastArtist } ?: ready.first()
        val next = bucket.removeFirst()
        out.add(next)
        lastArtist = artistKey(next.artist)
    }
    return listOf(tapped) + out
}

/** True when the device currently has an internet-capable network. */
private fun isOnline(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        ?: return true
    val network = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
}