package com.cadence.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.cadence.app.config.SettingsStore
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.PlaybackController
import com.cadence.app.recommend.ListeningHistory
import com.cadence.app.recommend.MetadataRecommender
import com.cadence.app.playback.QueuedSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

private const val RECOMMENDATION_COUNT = 6

/** Number of candidate slots in the ONNX model (n_tracks from manifest.json). */
private const val MODEL_TRACK_COUNT = 64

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
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var modelStatus by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var recommendedTracks by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var inferenceError by remember { mutableStateOf<String?>(null) }
    var queuedSongs by remember { mutableStateOf<List<QueuedSong>>(emptyList()) }

    // ── Home sections state ──────────────────────────────────────────
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var historyEntries by remember {
        mutableStateOf<List<ListeningHistory.Entry>>(emptyList())
    }
    var sectionsLoading by remember { mutableStateOf(false) }

    // Recommended smart mix state (Spotify-based)
    var recommendedEntries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var recommendedLoading by remember { mutableStateOf(false) }

    // Load recommendations + home data
    LaunchedEffect(refreshSignal) {
        loading = true
        inferenceError = null
        sectionsLoading = true
        recommendedLoading = true

        // Listening preferences from the same prefs blob Settings writes
        val prefs = context.getSharedPreferences("com.cadence.app.prefs", 0)
        val savedSettings = SettingsStore.load(prefs)
        val preferredArtists = savedSettings.preferredArtists
        val preferredGenres = savedSettings.preferredGenres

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

                // Filter out any with null trackId (shouldn't happen, but just in case)
                allEntries.filter { it.trackId.isNotEmpty() }
            }
        }

        val result = withContext(Dispatchers.Default) {
            runCatching {
                // Map pool tracks to model slots (0..63) and take newest ~10 as seed
                val candidatePool = candidatePoolResult.getOrNull() ?: emptyList()
                val seedEntries = candidatePool.takeLast(10).distinctBy { it.trackId }
                val seedSlots = seedEntries.map { trackIdToSlot(it.trackId) }.toIntArray()
                val rankedSlots = ranker.topK(seedSlots, RECOMMENDATION_COUNT)

                // Map ranked slots back to real pool tracks
                if (candidatePool.isEmpty() || rankedSlots.isEmpty()) {
                    emptyList()
                } else {
                    // Group pool tracks by slot id
                    val tracksBySlot = candidatePool.groupBy { trackIdToSlot(it.trackId) }
                    
                    // For each ranked slot, pick 1-2 distinct tracks:
                    // preference matches first, then non-seed tracks, then any track.
                    val resultEntries = mutableListOf<ListeningHistory.Entry>()
                    val seedTrackIds = seedEntries.map { it.trackId }.toSet()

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
                        resultEntries.addAll(available.take(toTake))

                        // Stop when we have enough recommendations (up to ~6-8)
                        if (resultEntries.size >= 8) break
                    }

                    resultEntries
                }
            }
        }

        loading = false
        if (result.isSuccess) {
            modelStatus = 1
            recommendedTracks = result.getOrNull() ?: emptyList()
            // Also update recommendedEntries for backward compatibility with SmartMixTile
            recommendedEntries = recommendedTracks
        } else {
            modelStatus = -1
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
            val spotifyDeferred = async(Dispatchers.IO) {
                try {
                    val token = prefs.getString("spotify_access_token", "") ?: ""

                    if (token.isNotEmpty()) {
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

                        // Combine all tracks
                        val allTracks = likedTracks + playlistTracks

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

                                // Convert to Entries
                                recommendedEntries = recommender.mixEntries(recommendedTracks)
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Fail gracefully - keep empty recommendedEntries
                } finally {
                    recommendedLoading = false
                }
            }
            awaitAll(playlistsDeferred, historyDeferred, spotifyDeferred)
        }

        sectionsLoading = false
    }

    LaunchedEffect(Unit) {
        queuedSongs = withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.load()?.second ?: emptyList() }
                .getOrDefault(emptyList())
        }
    }

    // ── Precomputed values (read once, pass plain values down) ─────────
    val smartMixColors = rememberSmartMixColors()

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
                // Persist the played list to the queue repo first (blocking IO),
                // so the Queue tab shows it immediately. Spotify entries were
                // already resolved to a playable video id above, so they need no
                // further resolution; YouTube ids must be resolved by the player.
                val queuedSongs = entries.map { entry ->
                    val trackId = entry.trackId
                    val spotify = trackId.startsWith("spotify:")
                    QueuedSong(
                        id = trackId,
                        title = entry.title ?: "Unknown",
                        artist = entry.artist ?: "Unknown Artist",
                        durationMs = 0,
                        localUri = null,
                        needsResolution = !spotify,
                        source = if (spotify) "spotify" else "youtube"
                    )
                }
                app.queueRepository.replaceAll(queuedSongs, 0, 0L)

                val mediaItems = entries.map { entry ->
                    val meta = MediaMetadata.Builder()
                        .setTitle(entry.title ?: "Unknown")
                        .setArtist(entry.artist ?: "Unknown Artist")

                    // Resolve Spotify tracks via spotifyResolver
                    val uri = if (entry.trackId.startsWith("spotify:")) {
                        // Extract Spotify track ID from "spotify:track:<id>" or use as-is
                        val spotifyId = entry.trackId.substringAfterLast(":")
                        val videoId = app.spotifyResolver.resolveVideoId(entry.title ?: "", entry.artist ?: "")

                        videoId?.let { "app://$it" } ?: "app://${entry.trackId}"
                    } else {
                        // YouTube track - keep existing behavior
                        "app://${entry.trackId}"
                    }

                    MediaItem.Builder()
                        .setUri(android.net.Uri.parse(uri))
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
        { songs: List<PlaylistSong> ->
            if (songs.isEmpty()) return@remember
            playScope.launch(Dispatchers.IO) {
                // Persist the played list to the queue repo first (blocking IO),
                // so the Queue tab shows it immediately. PlaylistSong already
                // carries its own source/resolution flags — keep them as-is.
                app.queueRepository.replaceAll(
                    songs.map { song ->
                        QueuedSong(
                            id = song.id,
                            title = song.title,
                            artist = song.artist,
                            durationMs = song.durationMs,
                            localUri = song.localUri,
                            // PlaylistSong has no needsResolution field; an online track
                            // (no local file) is exactly the one that needs resolving.
                            needsResolution = song.localUri == null,
                            source = song.source
                        )
                    },
                    0,
                    0L
                )

                val mediaItems = songs.map { song ->
                    val uri: android.net.Uri = if (song.localUri != null) {
                        android.net.Uri.fromFile(File(song.localUri!!))
                    } else {
                        // Handle Spotify tracks - resolve via spotifyResolver
                        val uriString = if (song.source == "spotify") {
                            val videoId = app.spotifyResolver.resolveVideoId(song.title, song.artist)
                            videoId?.let { "app://$it" } ?: "app://${song.id}"
                        } else {
                            // YouTube track - keep existing behavior
                            "app://${song.id}"
                        }
                        android.net.Uri.parse(uriString)
                    }

                    val meta = MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist)
                    song.thumbnailUrl?.let { url -> meta.setArtworkUri(android.net.Uri.parse(url)) }
                    MediaItem.Builder().setUri(uri).setMediaMetadata(meta.build()).build()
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

    // ── UI ───────────────────────────────────────────────────────────

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { HeroCard(modelStatus = modelStatus) }

        // Recommended header
        item {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Recommended for you", style = MaterialTheme.typography.titleMedium,
                      modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onRefreshCallback.value, enabled = !loading) {
                    Icon(Icons.Default.Refresh, contentDescription = null,
                          modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Refresh")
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
            if (recommendedTracks.isEmpty()) {
                item {
                    Text("Play a few tracks to get recommendations",
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                items(recommendedTracks, key = { entry -> "rec_${entry.trackId}" }) { entry ->
                    RecentPlayedRow(entry = entry,
                        onClick = { playEntryListCallback(listOf(entry)) })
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
                    SmartMixTile(
                        mixId = "discover_weekly", name = "Discover Weekly", idx = 1,
                        colors = smartMixColors,
                        history = historyEntries,
                        onClick = { playEntryListCallback(entriesForMix("discover_weekly", historyEntries)) }
                    )
                }
                item(key = "mix_daily_mix_1") {
                    SmartMixTile(
                        mixId = "daily_mix_1", name = "Daily Mix 1", idx = 2,
                        colors = smartMixColors,
                        history = historyEntries,
                        onClick = { playEntryListCallback(entriesForMix("daily_mix_1", historyEntries)) }
                    )
                }
                item(key = "mix_daily_mix_2") {
                    SmartMixTile(
                        mixId = "daily_mix_2", name = "Daily Mix 2", idx = 3,
                        colors = smartMixColors,
                        history = historyEntries,
                        onClick = { playEntryListCallback(entriesForMix("daily_mix_2", historyEntries)) }
                    )
                }
                item(key = "mix_liked") {
                    SmartMixTile(
                        mixId = "liked", name = "Liked", idx = 4,
                        colors = smartMixColors,
                        history = historyEntries,
                        onClick = { playEntryListCallback(entriesForMix("liked", historyEntries)) }
                    )
                }

                // User-playlist tiles with stable keys
                items(playlists, key = { p -> "playlist_${p.id}" }) { p ->
                    PlaylistCoverTile(playlist = p, onClick = { playPlaylistSongsCallback(p.songs) })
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
        item {
            val pinned = playlists.filter { it.pinned }
            val displayItems: List<Any> = if (pinned.isEmpty()) {
                listOf("discover_weekly", "daily_mix_1", "daily_mix_2", "liked")
            } else pinned.toList()

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(bottom = 4.dp)
            ) {
                items(displayItems, key = {
                    when (it) {
                        is Playlist -> "sd_playlist_${it.id}"
                        is String -> "sd_mix_$it"
                        else -> "sd_${it.hashCode()}"
                    }
                }) { item ->
                    when (item) {
                        is Playlist -> CircularPlaylistTile(playlist = item,
                            onClick = { playPlaylistSongsCallback(item.songs) })
                        is String -> {
                            val (name, idx) = when (item) {
                                "discover_weekly" -> ("Discover Weekly" to 1)
                                "daily_mix_1"     -> ("Daily Mix 1" to 2)
                                "daily_mix_2"     -> ("Daily Mix 2" to 3)
                                "liked"           -> ("Liked" to 4)
                                else              -> ("Mixer" to 0)
                            }
                            CircularSmartMixTile(name = name, index = idx,
                                mixId = item, history = historyEntries, colors = smartMixColors,
                                onClick = { playEntryListCallback(entriesForMix(item, historyEntries)) })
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
            items(historyEntries.take(8), key = { e -> "history_${e.trackId}_${e.timestamp}" }) { entry ->
                RecentPlayedRow(entry = entry,
                    onClick = { playEntryListCallback(listOf(entry)) })
            }
        }

        // Now Playing Card (preserved from original)
        item { NowPlayingCard(songs = queuedSongs, controller = controller) }
    }
}

// ── Smart-mix helper ─────────────────────────────────────────────────

/** Return the history-entry subset for [mixId]. */
internal fun entriesForMix(mixId: String, entries: List<ListeningHistory.Entry>):
        List<ListeningHistory.Entry> =
    when (mixId) {
        "discover_weekly" -> entries.take(10)
        "daily_mix_1"     -> entries.take(5)
        "daily_mix_2"     -> entries.drop(5).take(5)
        "liked"           -> {
            val completed = entries.filter { it.completedMs > 0 }
            if (completed.isNotEmpty()) completed else entries
        }
        "recommended"     -> entries  // Return all recommended entries
        else              -> emptyList()
    }

// ── Preserved composables ────────────────────────────────────────────

@Composable
private fun HeroCard(modelStatus: Int) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(),
                 colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Cadence", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(4.dp))
            Text("Smarter, calmer listening", style = MaterialTheme.typography.bodyMedium,
                 color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            SuggestionChip(onClick = {}, label = { Text(when (modelStatus) {
                1 -> "Model ready"; -1 -> "Model unavailable"; else -> "Checking model…"
            }) })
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

@Composable
private fun NowPlayingCard(songs: List<QueuedSong>, controller: PlaybackController) {
    val connected = controller.connected
    val isPlaying = controller.isPlaying
    val fallback = songs.firstOrNull()
    val title = controller.currentTitle ?: fallback?.title
    val artist = controller.currentArtist ?: fallback?.artist

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Now playing", style = MaterialTheme.typography.labelLarge,
                 color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            if (title == null) {
                Text("Nothing queued — add tracks from your library", style = MaterialTheme.typography.bodyMedium)
            } else {
                val durationText = fallback?.let { " · ${formatDuration(it.durationMs)}" }
                val subtitle = artist?.let { "$it$durationText" } ?: durationText
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null,
                         modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall,
                             maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!subtitle.isNullOrBlank()) {
                            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                                 color = MaterialTheme.colorScheme.onSurfaceVariant,
                                 maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { controller.play() }, enabled = connected && !isPlaying) { Text("Play") }
                    OutlinedButton(onClick = { controller.pause() }, enabled = connected && isPlaying) { Text("Pause") }
                    OutlinedButton(onClick = { controller.next() }, enabled = connected) { Text("Next") }
                }
                Spacer(Modifier.height(4.dp))
                Text(if (connected) "Ready" else "Connecting to player…",
                     style = MaterialTheme.typography.labelSmall,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Duration formatter shared with PlaylistsScreen. */
internal fun formatDuration(ms: Int): String {
    val totalSeconds = ms / 1000
    return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60)
}

// ── Section composables ────────────────────────────────────────────

@Composable
private fun SmartMixTile(
    mixId: String, name: String, idx: Int,
    colors: List<Color>,
    history: List<ListeningHistory.Entry>, onClick: () -> Unit
) {
    val subset = entriesForMix(mixId, history)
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

@Composable
private fun CircularPlaylistTile(playlist: Playlist, onClick: () -> Unit) {
    val coverUrl = playlist.coverUri
        ?: playlist.songs.firstNotNullOfOrNull { it.thumbnailUrl }
    val hasImage = !coverUrl.isNullOrBlank()

    Column(horizontalAlignment = Alignment.CenterHorizontally,
           modifier = Modifier.clickable(onClick = onClick)) {
        Box(modifier = Modifier.size(64.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            if (hasImage) {
                AsyncImage(
                    model = coverUrl!!,
                    contentDescription = "${playlist.name} cover",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(64.dp).clip(CircleShape)
                )
            }
            // No icon placeholder — plain colored circle when no image
        }
        Spacer(Modifier.height(4.dp))
        Text(playlist.name, style = MaterialTheme.typography.labelSmall,
             maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
    }
}

@Composable
private fun CircularSmartMixTile(
    name: String, index: Int, mixId: String,
    history: List<ListeningHistory.Entry>,
    colors: List<Color>,
    onClick: () -> Unit
) {
    val subset = entriesForMix(mixId, history)
    val thumbnailUrl = subset.firstOrNull()?.thumbnailUrl
    val bgColor = colors[index % colors.size]

    Column(horizontalAlignment = Alignment.CenterHorizontally,
           modifier = Modifier.clickable(onClick = onClick)) {
        Box(modifier = Modifier.size(64.dp).clip(CircleShape).background(bgColor),
            contentAlignment = Alignment.Center) {
            thumbnailUrl?.let { url ->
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
        Text(name, style = MaterialTheme.typography.labelSmall,
             maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
    }
}

@Composable
private fun RecentPlayedRow(
    entry: ListeningHistory.Entry,
    onClick: () -> Unit
) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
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
}