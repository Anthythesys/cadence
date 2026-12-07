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
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueuedSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal val FIRST_LAUNCH_SEED = intArrayOf(0, 1, 2, 3, 4, 5, 6)

private const val RECOMMENDATION_COUNT = 6

/** Color palette for smart-mix placeholder icon backgrounds. */
private val SMART_MIX_COLORS = listOf(
    /* placeholder colors; real values resolved inside @Composable via getMixColor() */
    0, 1, 2, 3
)

/** Resolve cyclic placeholder color for a smart-mix tile. */
@Composable
private fun getMixColor(idx: Int): Color = listOf(
    MaterialTheme.colorScheme.primaryContainer,
    MaterialTheme.colorScheme.secondaryContainer,
    MaterialTheme.colorScheme.tertiaryContainer,
    MaterialTheme.colorScheme.surfaceVariant
)[idx % 4]

@Composable
fun HomeScreen(
    app: CadenceApp,
    controller: PlaybackController,
    refreshSignal: Int,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    var modelStatus by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<Int>?>(null) }
    var inferenceError by remember { mutableStateOf<String?>(null) }
    var queuedSongs by remember { mutableStateOf<List<QueuedSong>>(emptyList()) }

    // ── Home sections state ──────────────────────────────────────────
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var historyEntries by remember {
        mutableStateOf<List<com.cadence.app.recommend.ListeningHistory.Entry>>(emptyList())
    }
    var sectionsLoading by remember { mutableStateOf(false) }

    // Load recommendations + home data
    LaunchedEffect(refreshSignal) {
        loading = true
        inferenceError = null
        sectionsLoading = true
        val result = withContext(Dispatchers.Default) {
            runCatching {
                val ranker = app.rankerRunner
                val recent = app.history.recent(10)
                val seed = if (recent.isEmpty()) FIRST_LAUNCH_SEED else recent
                ranker.topK(seed, RECOMMENDATION_COUNT)
            }
        }
        loading = false
        if (result.isSuccess) {
            modelStatus = 1
            suggestions = result.getOrNull()
        } else {
            modelStatus = -1
            suggestions = null
            val detail = result.exceptionOrNull()?.message
            inferenceError = detail?.ifEmpty { "Recommendation failed" } ?: "Recommendation failed"
        }

        // Load home sections in parallel
        val plResult = withContext(Dispatchers.IO) { runCatching { app.playlistRepository.load() } }
        plResult.onSuccess { playlists = it }

        val hResult = withContext(Dispatchers.IO) { runCatching { app.history.recentEntries(20) } }
        hResult.onSuccess { historyEntries = it }

        sectionsLoading = false
    }

    LaunchedEffect(Unit) {
        queuedSongs = withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.load()?.second ?: emptyList() }
                .getOrDefault(emptyList())
        }
    }

    // ── Shared helpers ───────────────────────────────────────────────

    /** Turn History entries into a playable queue. */
    fun playEntryList(entries: List<com.cadence.app.recommend.ListeningHistory.Entry>) {
        if (entries.isEmpty()) return
        val mediaItems = entries.map { e ->
            val meta = MediaMetadata.Builder()
                .setTitle(e.title ?: "Unknown")
                .setArtist(e.artist ?: "Unknown Artist")
            MediaItem.Builder()
                .setUri(android.net.Uri.parse("app://${e.trackId}"))
                .setMediaId(e.trackId)
                .setMediaMetadata(meta.build())
                .build()
        }
        controller.controller?.setMediaItems(mediaItems)
        controller.controller?.prepare()
        controller.controller?.play()
    }

    /** Build MediaItem list from playlist songs. */
    fun mediaItemsFor(songs: List<PlaylistSong>): List<MediaItem> = songs.map { song ->
        val uri = if (song.localUri != null) android.net.Uri.fromFile(File(song.localUri!!))
                  else android.net.Uri.parse("app://${song.id}")
        val meta = MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist)
        song.thumbnailUrl?.let { url -> meta.setArtworkUri(android.net.Uri.parse(url)) }
        MediaItem.Builder().setUri(uri).setMediaId(song.id).setMediaMetadata(meta.build()).build()
    }

    fun playPlaylistSongs(songs: List<PlaylistSong>) {
        if (songs.isEmpty()) return
        controller.controller?.setMediaItems(mediaItemsFor(songs))
        controller.controller?.prepare()
        controller.controller?.play()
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
                OutlinedButton(onClick = onRefresh, enabled = !loading) {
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
            suggestions?.let { ids ->
                if (ids.isEmpty()) {
                    item {
                        Text("No more recommendations right now — play a few tracks and try again.",
                             style = MaterialTheme.typography.bodyMedium,
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                ids.forEachIndexed { index, trackId ->
                    item { RecommendationCard(rank = index + 1, trackId = trackId) }
                }
            }
        }

        // ═══ SECTION 1 – Your Playlists & Smart Mixes ═══════════════════
        item {
            Text("Your Playlists & Smart Mixes", style = MaterialTheme.typography.titleSmall,
                 modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)) {
                // Four static smart-mix tiles
                item {
                    SmartMixTile(
                        mixId = "discover_weekly", name = "Discover Weekly", iconRes = Icons.Default.PlayArrow, idx = 0,
                        history = historyEntries, onClick = { playEntryList(entriesForMix("discover_weekly", historyEntries)) }
                    )
                }
                item {
                    SmartMixTile(
                        mixId = "daily_mix_1", name = "Daily Mix 1", iconRes = Icons.Default.List, idx = 1,
                        history = historyEntries, onClick = { playEntryList(entriesForMix("daily_mix_1", historyEntries)) }
                    )
                }
                item {
                    SmartMixTile(
                        mixId = "daily_mix_2", name = "Daily Mix 2", iconRes = Icons.Default.PlayArrow, idx = 2,
                        history = historyEntries, onClick = { playEntryList(entriesForMix("daily_mix_2", historyEntries)) }
                    )
                }
                item {
                    SmartMixTile(
                        mixId = "liked", name = "Liked", iconRes = Icons.Default.Star, idx = 3,
                        history = historyEntries, onClick = { playEntryList(entriesForMix("liked", historyEntries)) }
                    )
                }

                // User-playlist tiles
                items(playlists) { p ->
                    PlaylistCoverTile(playlist = p, onClick = { playPlaylistSongs(p.songs) })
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

            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)) {
                items(displayItems) { item ->
                    when (item) {
                        is Playlist -> CircularPlaylistTile(playlist = item,
                            onClick = { playPlaylistSongs(item.songs) })
                        is String -> {
                            val (name, iconR) = when (item) {
                                "discover_weekly" -> ("Discover Weekly" to Icons.Default.PlayArrow)
                                "daily_mix_1"     -> ("Daily Mix 1" to Icons.Default.List)
                                "daily_mix_2"     -> ("Daily Mix 2" to Icons.Default.PlayArrow)
                                "liked"           -> ("Liked" to Icons.Default.Star)
                                else              -> ("Mixer" to Icons.Default.PlayArrow)
                            }
                            val idx = when (item) { "discover_weekly" -> 0; "daily_mix_1" -> 1;
                                                  "daily_mix_2" -> 2; else -> 3 }
                            CircularSmartMixTile(name = name, icon = iconR, index = idx,
                                mixId = item, history = historyEntries,
                                onClick = { playEntryList(entriesForMix(item, historyEntries)) })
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
            items(historyEntries.take(8)) { entry ->
                RecentPlayedRow(entry = entry,
                    onClick = { playEntryList(listOf(entry)) })
            }
        }

        // Now Playing Card (preserved from original)
        item { NowPlayingCard(songs = queuedSongs, controller = controller) }
    }
}

// ── Smart-mix helper ─────────────────────────────────────────────────

/** Return the history-entry subset for [mixId]. */
private fun entriesForMix(mixId: String, entries: List<com.cadence.app.recommend.ListeningHistory.Entry>):
        List<com.cadence.app.recommend.ListeningHistory.Entry> =
    when (mixId) {
        "discover_weekly" -> entries.take(10)
        "daily_mix_1"     -> entries.take(5)
        "daily_mix_2"     -> entries.drop(5).take(5)
        "liked"           -> {
            val completed = entries.filter { it.completedMs > 0 }
            if (completed.isNotEmpty()) completed else entries
        }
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
private fun RecommendationCard(rank: Int, trackId: Int) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Track #$trackId", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text("Rank #$rank", style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.size(12.dp))
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Text("#$rank", style = MaterialTheme.typography.labelLarge,
                     color = MaterialTheme.colorScheme.onPrimaryContainer,
                     modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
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

/** Duration formatter shared with PlaylistsScreen. */
internal fun formatDuration(ms: Int): String {
    val totalSeconds = ms / 1000
    return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60)
}

// ── Section composables ──────────────────────────────────────────────

@Composable
private fun SmartMixTile(
    mixId: String, name: String, iconRes: androidx.compose.ui.graphics.vector.ImageVector, idx: Int,
    history: List<com.cadence.app.recommend.ListeningHistory.Entry>, onClick: () -> Unit
) {
    val subset = entriesForMix(mixId, history)
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.size(width = 170.dp, height = 170.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp),
               verticalArrangement = Arrangement.SpaceBetween) {
            Box(modifier = Modifier.size(56.dp)
                    .background(getMixColor(idx), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(iconRes, contentDescription = null,
                     tint = MaterialTheme.colorScheme.onPrimaryContainer,
                     modifier = Modifier.size(28.dp))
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
    ElevatedCard(onClick = onClick,
                 modifier = Modifier.width(140.dp).height(170.dp),
                 shape = RoundedCornerShape(12.dp),
                 colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                if (!playlist.coverUri.isNullOrEmpty()) {
                    AsyncImage(model = File(playlist.coverUri!!),
                               contentDescription = "${playlist.name} cover",
                               contentScale = ContentScale.Crop,
                               modifier = Modifier.fillMaxSize())
                } else {
                    Box(modifier = Modifier.fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.List, contentDescription = null,
                             tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                             modifier = Modifier.size(32.dp))
                    }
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
    Column(horizontalAlignment = Alignment.CenterHorizontally,
           modifier = Modifier.clickable(onClick = onClick)) {
        Box(modifier = Modifier.size(64.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            if (!playlist.coverUri.isNullOrEmpty()) {
                AsyncImage(model = File(playlist.coverUri!!),
                           contentDescription = "${playlist.name} cover",
                           contentScale = ContentScale.Crop,
                           modifier = Modifier.size(64.dp))
            } else {
                Icon(Icons.Default.List, contentDescription = null,
                     tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                     modifier = Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(playlist.name, style = MaterialTheme.typography.labelSmall,
             maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
    }
}

@Composable
private fun CircularSmartMixTile(
    name: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    index: Int, mixId: String, history: List<com.cadence.app.recommend.ListeningHistory.Entry>,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
           modifier = Modifier.clickable(onClick = onClick)) {
        Box(modifier = Modifier.size(64.dp).clip(CircleShape).background(getMixColor(index)),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null,
                 tint = MaterialTheme.colorScheme.onPrimaryContainer,
                 modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(name, style = MaterialTheme.typography.labelSmall,
             maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
    }
}

@Composable
private fun RecentPlayedRow(
    entry: com.cadence.app.recommend.ListeningHistory.Entry,
    onClick: () -> Unit
) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PlayArrow, contentDescription = null,
                     tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                     modifier = Modifier.size(20.dp))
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
