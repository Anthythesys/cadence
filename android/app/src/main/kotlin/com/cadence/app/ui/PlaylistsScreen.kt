@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import com.cadence.app.CadenceApp
import com.cadence.app.data.DownloadRepository
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.SongFilters
import com.cadence.app.playback.buildMediaItem
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueuedSong
import com.cadence.app.recommend.DiscoveryRepository
import com.cadence.app.recommend.DiscoveryTrack
import com.cadence.app.recommend.ListeningHistory
import com.cadence.app.recommend.topGenresFrom
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.runCatching
import java.io.File

import androidx.compose.material3.CircularProgressIndicator

/**
 * Playlists screen: lists playlists, lets the user create, export, import,
 * view and play playlist songs, and download all online songs in a playlist.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    preferredGenres: List<String> = emptyList(),
    preferredArtists: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    var showNewPlaylistDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var showPlaylistSongs by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    // Let the agent open a playlist by id or exact name.
    DisposableEffect(Unit) {
        com.cadence.app.agent.AgentRuntime.registerUi(
            com.cadence.app.agent.AgentRuntime.AgentUi(
                selectPlaylist = { key ->
                    // Run the disk load on the composition scope: no thread blocks,
                    // state is written back on the main thread (same pattern as the
                    // cover-picker below). The agent request returns immediately.
                    scope.launch {
                        val match = withContext(Dispatchers.IO) {
                            runCatching { app.playlistRepository.load() }.getOrDefault(emptyList())
                                .firstOrNull { it.id == key || it.name.equals(key, ignoreCase = true) }
                        }
                        if (match != null) {
                            selectedPlaylistId = match.id
                            showPlaylistSongs = true
                        }
                    }
                }
            )
        )
        onDispose {
            com.cadence.app.agent.AgentRuntime.unregisterUi(
                com.cadence.app.agent.AgentRuntime.AgentUi(selectPlaylist = {})
            )
        }
    }
    // Detail views that REPLACE the list: a smart mix, or one of the two
    // synthetic playlists (Downloads / History) that used to be nav tabs.
    var openMixId by remember { mutableStateOf<String?>(null) }
    var openSynthetic by remember { mutableStateOf<SyntheticPlaylistKind?>(null) }
    // Counts shown on the synthetic rows, both read off the main thread.
    var downloadCount by remember { mutableIntStateOf(0) }
    var historyCount by remember { mutableIntStateOf(0) }
    val noticeMessage = remember { mutableStateOf<String?>(null) }
    // Smart-mix history (deduped, newest first) and the playlist-detail revision
    // counter: bumping the latter reloads the open playlist so newly added songs appear.
    var mixHistory by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    // The "Liked" smart mix reads LikedSongsRepository instead of guessing from
    // history: rows without a trackId cannot resolve, so they are dropped here.
    var likedEntries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    // Discovery-driven smart mixes (loaded from DiscoveryRepository).
    var discoverWeeklyEntries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var dailyMix1Entries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var dailyMix2Entries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    var playlistRevision by remember { mutableIntStateOf(0) }

    val downloadRepository: DownloadRepository = app.downloadRepository
    val playlistRepository: PlaylistRepository = app.playlistRepository
    var pendingAddSong by remember { mutableStateOf<PlaylistSong?>(null) }
    var confirmDeletePlaylist by remember { mutableStateOf<Playlist?>(null) }

    // State to track which playlist is picking a cover
    var pendingCoverPlaylistId by remember { mutableStateOf<String?>(null) }

    // Cover image picker launcher
    val coverPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { pickedUri ->
            pendingCoverPlaylistId?.let { playlistId ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        try {
                            context.contentResolver.openInputStream(pickedUri)?.use { inputStream ->
                                val coversDir = File(context.filesDir, "covers")
                                if (!coversDir.exists()) coversDir.mkdirs()
                                val coverFile = File(coversDir, "${playlistId}.jpg")
                                coverFile.outputStream().use { output ->
                                    inputStream.copyTo(output)
                                }
                                coverFile.absolutePath
                            }
                        } catch (e: Exception) {
                            null
                        }
                    }
                    result?.let { coverPath ->
                        val updated = playlists.map { p ->
                            if (p.id == playlistId) p.copy(coverUri = coverPath, updatedAt = System.currentTimeMillis()) else p
                        }
                        playlistRepository.save(updated)
                        playlists = updated
                        noticeMessage.value = "Cover updated"
                    } ?: run {
                        noticeMessage.value = "Failed to set cover"
                    }
                    pendingCoverPlaylistId = null
                }
            }
        }
    }

    // Load playlists on first composition
    LaunchedEffect(Unit) {
        loading = true
        playlists = withContext(Dispatchers.IO) {
            playlistRepository.load()
        }
        loading = false
    }

    // Smart mixes run over the same listening history as the Home tab, loaded once
    // off the main thread (recentEntries already dedupes by trackId).
    // The "Liked" mix is not a history slice: it is the real LikedSongsRepository
    // contents, mapped to entries so the detail screen / player can use them.
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            val history = runCatching { app.history.recentEntries(20).distinctBy { it.trackId } }
                .getOrDefault(emptyList())
            val liked = runCatching {
                // Re-read so likes made elsewhere are not stale until a relaunch.
                app.likedSongs.sync()
                app.likedSongs.entries()
            }
                .getOrDefault(emptyList())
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
            history to liked
        }
        mixHistory = loaded.first
        likedEntries = loaded.second
    }

    // Refresh just the "Liked" mix when the like set changes (queue swipe, player,
    // agent API), so a new like appears without reopening the screen.
    val likedIds by app.likedSongs.likedIds.collectAsState()
    LaunchedEffect(likedIds) {
        val liked = withContext(Dispatchers.IO) {
            runCatching { app.likedSongs.entries() }.getOrDefault(emptyList())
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
        likedEntries = liked
    }

    // Discovery-driven smart mixes (Discover Weekly, Daily Mix 1/2) from DiscoveryRepository.
    // Played pool = history entries + playlist songs mapped to DiscoveryTrack.
    // Wrapped in runCatching so failures degrade to empty lists (tiles hidden).
    LaunchedEffect(preferredGenres, preferredArtists) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                // Genre seeds from the local catalogue + saved genre chips. Failures
                // degrade to the artist-only discovery path (no crash, no empty mixes).
                // Preferences are passed in from the parent, which observes live setting
                // changes so these mixes refresh without an app restart.
                // Set the disliked predicate once per discovery loading cycle (idempotent)
                val isDisliked: (String, String) -> Boolean = app.dislikedSongs::isDisliked
                app.discoveryRepository.setDislikedPredicate(app.dislikedSongs::isDisliked)
                val topGenres = runCatching { topGenresFrom(app.genreCatalog.entries(), preferredGenres) }
                    .getOrDefault(preferredGenres.take(5))
                val topArtists = preferredArtists
                val genreOf: (String, String) -> String? = { title, artist ->
                    runCatching { app.genreCatalog.get(title, artist)?.genre }.getOrNull()
                }

                val playedPool = runCatching {
                    val historyEntries = app.history.recentEntries(200).distinctBy { it.trackId }
                    val playlistSongs = app.playlistRepository.load().flatMap { it.songs }
                    val pool = mutableListOf<DiscoveryTrack>()
                    for (entry in historyEntries) {
                        if (entry.trackId.isNotBlank()) {
                            pool += DiscoveryTrack(
                                id = entry.trackId,
                                title = entry.title ?: "",
                                artist = entry.artist ?: "",
                                thumbnailUrl = entry.thumbnailUrl,
                                isNew = false,
                                genre = genreOf(entry.title ?: "", entry.artist ?: "")
                            )
                        }
                    }
                    for (ps in playlistSongs) {
                        if (ps.id.isNotBlank()) {
                            pool += DiscoveryTrack(
                                id = ps.id,
                                title = ps.title,
                                artist = ps.artist,
                                thumbnailUrl = ps.thumbnailUrl,
                                isNew = false,
                                genre = genreOf(ps.title, ps.artist)
                            )
                        }
                    }
                    pool.distinctBy { it.id }
                }.getOrDefault(emptyList())

                val discoverWeekly = runCatching {
                    app.discoveryRepository.discoverWeekly(playedPool, limit = 50, force = false, topGenres = topGenres, preferredArtists = topArtists)
                }.getOrDefault(emptyList()).map { it.toEntry() }

                val dailyMix1 = runCatching {
                    app.discoveryRepository.dailyMix(0, playedPool, limit = 50, force = false, topGenres = topGenres, preferredArtists = topArtists)
                }.getOrDefault(emptyList()).map { it.toEntry() }

                val dailyMix2 = runCatching {
                    app.discoveryRepository.dailyMix(1, playedPool, limit = 50, force = false, topGenres = topGenres, preferredArtists = topArtists)
                }.getOrDefault(emptyList()).map { it.toEntry() }

                Triple(discoverWeekly, dailyMix1, dailyMix2)
            }
            discoverWeeklyEntries = result.first
            dailyMix1Entries = result.second
            dailyMix2Entries = result.third
        }
    }

    // Counts for the two synthetic playlists above the user list. The detail
    // screens list exactly these slices, so the numbers always agree.
    LaunchedEffect(Unit) {
        val counts = withContext(Dispatchers.IO) {
            runCatching {
                val downloads = runCatching { app.downloadRepository.load().size }.getOrDefault(0)
                val history = runCatching { app.history.recentEntries(HISTORY_LIST_LIMIT).size }.getOrDefault(0)
                downloads to history
            }.getOrDefault(0 to 0)
        }
        downloadCount = counts.first
        historyCount = counts.second
    }

    // Export to clipboard
    val onExport = {
        val json = playlistRepository.exportJson()
        val clip = ClipData.newPlainText("Cadence playlists", json)
        clipboard.setPrimaryClip(clip)
        exportError = "Playlists exported to clipboard"
    }

    // Import from clipboard
    val onImport = {
        val clip = clipboard.primaryClip
        if (clip != null && clip.getItemCount() > 0) {
            importText = clip.getItemAt(0).coerceToText(context).toString()
            showImportDialog = true
        } else {
            importError = "Clipboard is empty"
        }
    }

    // Handle import dialog submit
    val onImportSubmit: () -> Unit = {
        val text = importText
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                playlistRepository.importJson(text)
            }
            playlists = imported
            importError = null
            showImportDialog = false
            importText = ""
        }
    }

    // Play a smart mix: entries become the player's media items. The MediaController
    // calls MUST happen on the main thread (a background-thread call crashes the player).
    // Entries without a trackId (legacy history rows, blank-id liked rows) cannot
    // resolve, so they are dropped here too — the list never shows them.
    fun playSmartMix(entries: List<ListeningHistory.Entry>) {
        val playable = entries.filter { it.trackId.isNotBlank() }
        if (playable.isEmpty()) {
            noticeMessage.value = "Nothing to play in this mix"
            return
        }
        val mediaController = controller?.controller
        if (mediaController == null) {
            noticeMessage.value = "Player not connected"
            return
        }
        scope.launch {
            // Persist the played list to the queue repo first (blocking IO), so the
            // Queue tab shows this mix immediately — the controller alone never
            // touches queue.json. Mix entries are online tracks, so they keep the
            // needs-resolution flag and no local file.
            withContext(Dispatchers.IO) {
                app.queueRepository.replaceAll(
                    playable.map { entry ->
                        QueuedSong(
                            id = entry.trackId,
                            title = entry.title ?: "Unknown",
                            artist = entry.artist ?: "Unknown Artist",
                            durationMs = 0,
                            localUri = null,
                            needsResolution = true,
                            source = "youtube"
                        )
                    },
                    0,
                    0L
                )
            }
            val mediaItems = playable.map { entry -> mediaItemForEntry(entry) }
            withContext(Dispatchers.Main) {
                mediaController.setMediaItems(mediaItems)
                mediaController.prepare()
                mediaController.play()
            }
            noticeMessage.value = "Playing ${playable.size} ${if (playable.size == 1) "track" else "tracks"}"
        }
    }

    // Create new playlist
    val onCreatePlaylist = {
        val newPlaylist = playlistRepository.create(newPlaylistName)
        playlists = playlists + newPlaylist
        newPlaylistName = ""
        showNewPlaylistDialog = false
    }

    // Add song to playlist dialog
    val addSongToPlaylistDialog: (PlaylistSong) -> Unit = { song ->
        pendingAddSong = song
    }

    // The playlist detail REPLACES the list. Composed as a sibling of a
    // fillMaxSize() LazyColumn it would be laid out with zero size behind the
    // list (composed but never visible or hittable), so "View songs" would do
    // nothing. The two screens are therefore mutually exclusive via if/else.
    // Detail views (playlist / smart mix / synthetic playlist) are mutually
    // exclusive with the list, same as the playlist detail above.
    val selectedId = selectedPlaylistId
    val openMix = openMixId
    val openSyntheticKind = openSynthetic
    when {
        showPlaylistSongs && selectedId != null -> {
            PlaylistSongsScreen(
                app = app,
                controller = controller,
                playlistId = selectedId,
                revision = playlistRevision,
                onRevisionChange = { playlistRevision = it },
                onBack = { showPlaylistSongs = false; selectedPlaylistId = null },
                onAddSong = addSongToPlaylistDialog
            )
        }
        openMix != null -> {
            val entries = when (openMix) {
                "discover_weekly" -> discoverWeeklyEntries
                "daily_mix_1" -> dailyMix1Entries
                "daily_mix_2" -> dailyMix2Entries
                "liked" -> likedEntries
                else -> emptyList<ListeningHistory.Entry>()
            }
            MixSongsScreen(
                mixId = openMix,
                mixName = mixNameFor(openMix),
                entries = entries,
                controller = controller,
                notice = noticeMessage,
                onBack = { openMixId = null },
                onPlay = { entries -> playSmartMix(entries) }
            )
        }
        openSyntheticKind != null -> {
            SyntheticPlaylistScreen(
                kind = openSyntheticKind,
                app = app,
                controller = controller,
                notice = noticeMessage,
                onBack = { openSynthetic = null }
            )
        }
        else -> {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
        // Compact action row: the app-level top bar already shows the tab title,
        // and a nested TopAppBar left no vertical room for content in landscape.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Create lives here so it is reachable in both orientations without
            // scrolling (the empty state below the fold is not always visible).
            androidx.compose.material3.Button(onClick = { showNewPlaylistDialog = true }) {
                Text("Create playlist")
            }
            IconButton(onClick = onExport) {
                Icon(Icons.Default.Share, contentDescription = "Export playlists")
            }
            IconButton(onClick = onImport) {
                Icon(Icons.Default.Add, contentDescription = "Import playlists")
            }
        }
        }

        // Export/import feedback (these were set but never rendered)
        (exportError ?: importError)?.let { message ->
            item {
            Text(
                text = message,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            )
            }
        }

        // Transient feedback: cover updated, pin toggles, smart-mix playback
        val notice = noticeMessage.value
        notice?.let { message ->
            item(key = "notice") {
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                )
            }
        }
                if (loading) {
                    item { Text("Loading playlists…") }
                } else if (playlists.isEmpty()) {
                    item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.List, contentDescription = null, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("No playlists yet")
                        Spacer(Modifier.height(4.dp))
                        Text("Create your first playlist below")
                    }
                    }
                } else {
                    // Smart mixes: Discover Weekly, Daily Mix 1/2 from DiscoveryRepository,
                    // plus the real Liked list. Empty tiles are hidden.
                    val smartMixData = listOf(
                        Triple("discover_weekly", "Discover Weekly", discoverWeeklyEntries),
                        Triple("daily_mix_1", "Daily Mix 1", dailyMix1Entries),
                        Triple("daily_mix_2", "Daily Mix 2", dailyMix2Entries),
                        Triple("liked", "Liked", likedEntries)
                    )
                    if (smartMixData.any { it.third.isNotEmpty() }) {
                        item(key = "smart_mixes") {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Smart Mixes",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(bottom = 4.dp)
                                ) {
                                    items(smartMixData, key = { mix -> "mix_${mix.first}" }) { (mixId, mixName, entries) ->
                                        if (entries.isNotEmpty()) {
                                            SmartMixChip(
                                                name = mixName,
                                                trackCount = entries.size,
                                                // Tiles open the mix detail; playback starts
                                                // from the detail's Play button.
                                                onClick = { openMixId = mixId }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Synthetic playlists live above the user playlists: these two
                    // used to be bottom-nav tabs and are now regular lists here.
                    item(key = "synthetic_playlists") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SyntheticPlaylistRow(
                                title = "Downloads",
                                icon = Icons.Default.ShoppingCart,
                                count = downloadCount,
                                onClick = { openSynthetic = SyntheticPlaylistKind.DOWNLOADS }
                            )
                            SyntheticPlaylistRow(
                                title = "History",
                                icon = Icons.Default.List,
                                count = historyCount,
                                onClick = { openSynthetic = SyntheticPlaylistKind.HISTORY }
                            )
                        }
                    }
                    items(playlists, key = { it.id }) { playlist ->
                        PlaylistCard(
                            playlist = playlist,
                            onSelect = { selectedPlaylistId = playlist.id; showPlaylistSongs = true },
                            onDelete = { confirmDeletePlaylist = playlist },
                            onPickCover = { playlistId ->
                                pendingCoverPlaylistId = playlistId
                                coverPickerLauncher.launch("image/*")
                            },
                            onTogglePin = { playlistId, pinned ->
                                scope.launch {
                                    val updated = withContext(Dispatchers.IO) {
                                        val mapped = playlists.map { p ->
                                            if (p.id == playlistId) p.copy(pinned = pinned, updatedAt = System.currentTimeMillis()) else p
                                        }
                                        playlistRepository.save(mapped)
                                        mapped
                                    }
                                    playlists = updated
                                    noticeMessage.value = if (pinned) "Pinned to Speed Dial" else "Unpinned from Speed Dial"
                                }
                            }
                        )
                    }
                }

    }
    } // end: list is hidden while the playlist detail is showing
    } // end: when (detail / list)

    // Dialogs live OUTSIDE the LazyColumn: an item is only composed while it is
    // on-screen, so dialogs placed in an off-screen item never render at all.
                if (showNewPlaylistDialog) {
                    NewPlaylistDialog(
                        name = newPlaylistName,
                        onNameChange = { newPlaylistName = it },
                        onCreate = onCreatePlaylist,
                        onCancel = { showNewPlaylistDialog = false }
                    )
                }

                // Import dialog
                if (showImportDialog) {
                    ImportDialog(
                        text = importText,
                        onTextChange = { importText = it },
                        onSubmit = onImportSubmit,
                        onCancel = { showImportDialog = false }
                    )
                }

                // Add-to-playlist dialog
                val pendingSong = pendingAddSong
                if (pendingSong != null) {
                    AddSongToPlaylistDialog(
                        song = pendingSong,
                        playlistRepository = playlistRepository,
                        onAdded = {
                            playlistRevision++
                            scope.launch {
                                playlists = withContext(Dispatchers.IO) { playlistRepository.load() }
                            }
                        },
                        onDismiss = { pendingAddSong = null }
                    )
                }

                // Confirm delete dialog
                val toDelete = confirmDeletePlaylist
                if (toDelete != null) {
                    ConfirmDeleteDialog(
                        playlist = toDelete,
                        playlistRepository = playlistRepository,
                        onDeleted = { playlists = playlists.filterNot { it.id == toDelete.id } },
                        onDismiss = { confirmDeletePlaylist = null }
                    )
                }
}

/** One playlist card in the list. */
@Composable
private fun PlaylistCard(
    playlist: Playlist,
    onSelect: () -> Unit,
    onDelete: (Playlist) -> Unit,
    onPickCover: (String) -> Unit,
    onTogglePin: (String, Boolean) -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onSelect
    ) {
        Row(modifier = Modifier.padding(16.dp)) {
            // Cover thumbnail
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        color = if (playlist.coverUri != null) Color.Transparent else MaterialTheme.colorScheme.surfaceVariant
                    )
            ) {
                if (playlist.coverUri != null) {
                    AsyncImage(
                        model = File(playlist.coverUri!!),
                        contentDescription = "Playlist cover",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(48.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .padding(12.dp)
                            .background(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.List,
                            contentDescription = "Playlist cover",
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(playlist.name, style = MaterialTheme.typography.titleMedium)
                    if (playlist.pinned) {
                        Spacer(Modifier.size(4.dp))
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = "Pinned to Speed Dial",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("${playlist.songs.size} ${if (playlist.songs.size == 1) "song" else "songs"}",
                     style = MaterialTheme.typography.bodyMedium,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Offline", style = MaterialTheme.typography.labelSmall,
                         color = if (playlist.isOffline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.size(8.dp))
                    if (playlist.isOffline) {
                        Icon(Icons.Default.Check, contentDescription = "Offline playlist",
                             modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            // Action buttons column
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onPickCover(playlist.id) }) {
                        Text(if (playlist.coverUri != null) "Change cover" else "Cover")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onTogglePin(playlist.id, !playlist.pinned) }) {
                        Text(if (playlist.pinned) "Unpin" else "Pin")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onSelect) {
                        Icon(Icons.Default.List, contentDescription = "View songs")
                    }
                    IconButton(onClick = { onDelete(playlist) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete playlist")
                    }
                }
            }
        }
    }
}

/** Dialog to create a new playlist. */
@Composable
internal fun NewPlaylistDialog(
    name: String,
    onNameChange: (String) -> Unit,
    onCreate: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("New playlist") },
        text = {
            TextField(
                value = name,
                onValueChange = onNameChange,
                label = { Text("Playlist name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
            )
        },
        confirmButton = {
            TextButton(onClick = onCreate) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    )
}

/** Dialog to import playlists from clipboard. */
@Composable
private fun ImportDialog(
    text: String,
    onTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Import playlists") },
        text = {
            TextField(
                value = text,
                onValueChange = onTextChange,
                label = { Text("JSON text") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 5,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
            )
        },
        confirmButton = {
            TextButton(onClick = onSubmit) { Text("Import") }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    )
}

/** Screen showing songs in a playlist, with play-all and download-all actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistSongsScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    playlistId: String,
    /** Revision owned by the list screen: bumping it re-reads the playlist from disk. */
    revision: Int,
    onRevisionChange: (Int) -> Unit,
    onBack: () -> Unit,
    onAddSong: (PlaylistSong) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf<Boolean>(false) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    
    // Sort mode persisted in prefs
    val prefs = remember {
        context.getSharedPreferences("com.cadence.app.prefs", Context.MODE_PRIVATE)
    }
    var sortMode by remember { mutableStateOf(prefs.getString("playlist_sort_mode", "default") ?: "default") }
    
    // Load playlist off the main thread via produceState; updates when revision or sortMode changes
    val sortedPlaylist by produceState<Playlist?>(null, revision, sortMode) {
        val playlist = withContext(Dispatchers.IO) {
            app.playlistRepository.load().firstOrNull { it.id == playlistId }
        }
        if (playlist != null) {
            val sortedSongs = when (sortMode) {
                "genre" -> playlist.songs.sortedWith(
                    compareByDescending<PlaylistSong> { it.genre != null }
                        .thenBy { it.genre ?: "" }
                        .thenBy { it.artist }
                )
                "artist" -> playlist.songs.sortedBy { it.artist }
                else -> playlist.songs
            }
            value = playlist.copy(songs = sortedSongs)
        } else {
            value = null
        }
        loaded = true
    }
    // "Playlist not found" navigation only after the async load has resolved
    LaunchedEffect(sortedPlaylist, loaded) {
        if (!loaded && sortedPlaylist == null) {
            // Still loading — do nothing; the placeholder is shown above
            return@LaunchedEffect
        }
        // Load has completed; if playlist is still null, navigate back
        if (sortedPlaylist == null) {
            onBack()
        }
    }

    // Loading placeholder shown while the async IO load hasn't resolved yet
    if (!loaded) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(12.dp))
            Text("Loading playlist…")
        }
        return@PlaylistSongsScreen
    }
    
    val songs = sortedPlaylist?.songs
        ?.let { SongFilters.filterAndDeduplicate(
            it,
            getTitle = { it.title },
            getArtist = { it.artist },
            getDuration = { it.durationMs }
        ) } ?: emptyList()
    
    val onSortModeChange = { newMode: String ->
        sortMode = newMode
        prefs.edit().putString("playlist_sort_mode", newMode).apply()
    }

    val onDownloadAll: () -> Unit = {
        downloading = true
        downloadError = null
        scope.launch {
            val downloadResults = withContext(Dispatchers.IO) {
                val resolver = app.resolver
                songs
                    .filterNot { it.localUri != null }
                    .map { song ->
                        val result = resolver.resolve(song.id)
                        if (result is com.cadence.app.playback.ResilientStreamResolver.ResolverResult.Success) {
                            app.downloadRepository.download(song, result.url, result.headers)
                        } else null
                    }
                    .filterNotNull()
            }
            downloading = false
            if (downloadResults.isEmpty()) {
                downloadError = "No online songs to download"
            } else {
                downloadError = "Downloaded ${downloadResults.size} songs"
            }
        }
    }

    Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            // Compact header: the app-level top bar already shows the tab title,
            // and a nested TopAppBar left no vertical room for content in landscape.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
                Text(
                    text = sortedPlaylist?.name ?: "Playlist",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                IconButton(onClick = onDownloadAll) {
                    if (downloading) {
                        androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Default.ShoppingCart, contentDescription = "Download all")
                    }
                }
            }
            // Sort mode selector
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Sort:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilterChip(
                    selected = sortMode == "default",
                    onClick = { onSortModeChange("default") },
                    label = { Text("Default") }
                )
                FilterChip(
                    selected = sortMode == "genre",
                    onClick = { onSortModeChange("genre") },
                    label = { Text("Genre") }
                )
                FilterChip(
                    selected = sortMode == "artist",
                    onClick = { onSortModeChange("artist") },
                    label = { Text("Artist") }
                )
            }
                if (songs.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.List, contentDescription = null, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("No songs in playlist")
                        Spacer(Modifier.height(4.dp))
                        Text("Add songs from search or local library")
                    }
                } else {
                    // Eager list inside the screen's verticalScroll (a nested
                    // LazyColumn would be measured with infinite height).
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        songs.forEach { song ->
                            PlaylistSongCard(
                                song = song,
                                onAddToPlaylist = onAddSong,
                                onRemove = {
                                    app.playlistRepository.removeSong(playlistId, it.id)
                                    onRevisionChange(revision + 1)
                                }
                            )
                        }
                    }
                }

                // Play all button
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    IconButton(
                        onClick = {
                            val mediaItems = songs.map { song ->
                                val localFile = song.localUri?.let { java.io.File(it) }
                                buildMediaItem(
                                    id = song.id,
                                    title = song.title,
                                    artist = song.artist,
                                    thumbnailUrl = song.thumbnailUrl,
                                    localFile = localFile,
                                    playlistName = sortedPlaylist?.name
                                )
                            }
                            if (mediaItems.isNotEmpty()) {
                                val mediaController = controller?.controller
                                if (mediaController != null) {
                                    scope.launch {
                                        // Persist the played list to the queue repo first
                                        // (blocking IO), so the Queue tab shows what plays —
                                        // the controller alone never touches queue.json.
                                        // Each song keeps its own localUri / source.
                                        withContext(Dispatchers.IO) {
                                            app.queueRepository.replaceAll(
                                                songs.map { song ->
                                                    QueuedSong(
                                                        id = song.id,
                                                        title = song.title,
                                                        artist = song.artist,
                                                        durationMs = song.durationMs,
                                                        localUri = song.localUri,
                                                        // No local file is exactly the track
                                                        // that needs the player to resolve it.
                                                        needsResolution = song.localUri == null,
                                                        source = song.source,
                                                        playlistName = sortedPlaylist?.name
                                                    )
                                                },
                                                0,
                                                0L
                                            )
                                        }
                                        // Controller calls MUST happen on the main thread.
                                        withContext(Dispatchers.Main) {
                                            mediaController.setMediaItems(mediaItems)
                                            mediaController.prepare()
                                            mediaController.play()
                                        }
                                    }
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.List, contentDescription = "Play all")
                    }
                    Spacer(Modifier.size(12.dp))
                    Text("Play all", style = MaterialTheme.typography.bodyLarge)
                }

                // Download status
            downloadError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
    }
}

/** One song in a playlist. */
@Composable
private fun PlaylistSongCard(
    song: PlaylistSong,
    onAddToPlaylist: (PlaylistSong) -> Unit,
    onRemove: (PlaylistSong) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(16.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(mmSs(song.durationMs.toLong()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.size(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = { onAddToPlaylist(song) }) {
                    Icon(Icons.Default.Add, contentDescription = "Add to another playlist")
                }
                IconButton(onClick = { onRemove(song) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove from playlist")
                }
            }
        }
    }
}

/** Dialog to add [song] to an existing or newly created playlist. */
@Composable
internal fun AddSongToPlaylistDialog(
    song: PlaylistSong,
    playlistRepository: PlaylistRepository,
    onAdded: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var newPlaylistName by remember { mutableStateOf("") }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }

    val playlists by produceState<List<Playlist>>(emptyList()) {
        value = withContext(Dispatchers.IO) { playlistRepository.load() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add song to playlist") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(8.dp)
            ) {
                if (playlists.isNotEmpty()) {
                    Text("Select existing playlist:", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        playlists.forEach { playlist ->
                            FilterChip(
                                selected = selectedPlaylistId == playlist.id,
                                onClick = { selectedPlaylistId = playlist.id },
                                label = { Text(playlist.name) }
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text("No playlists yet")
                }
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("New playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val existingId = selectedPlaylistId
                val name = newPlaylistName.trim()
                if (existingId == null && name.isEmpty()) return@TextButton
                scope.launch {
                    withContext(Dispatchers.IO) {
                        if (existingId != null) {
                            playlistRepository.addSong(existingId, song)
                        } else {
                            val newPly = playlistRepository.create(name)
                            playlistRepository.addSong(newPly.id, song)
                        }
                    }
                    onAdded()
                    onDismiss()
                }
            }) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/** Confirm delete dialog. */
@Composable
private fun ConfirmDeleteDialog(
    playlist: Playlist,
    playlistRepository: PlaylistRepository,
    onDeleted: () -> Unit = {},
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete playlist?") },
        text = { Text("This removes \"${playlist.name}\" and its ${playlist.songs.size} songs. This can't be undone.") },
        confirmButton = {
            TextButton(onClick = {
                playlistRepository.delete(playlist.id)
                onDeleted()
                onDismiss()
            }) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** The four smart mixes offered on the Playlists tab, in display order. */
private val SMART_MIXES: List<Pair<String, String>> = listOf(
    "discover_weekly" to "Discover Weekly",
    "daily_mix_1" to "Daily Mix 1",
    "daily_mix_2" to "Daily Mix 2",
    "liked" to "Liked"
)

/**
 * Build the media item for a history entry: `app://<trackId>` for online tracks
 * (entries never carry a local file), with title/artist/artwork metadata.
 */
private fun mediaItemForEntry(entry: ListeningHistory.Entry): MediaItem =
    buildMediaItem(
        id = entry.trackId,
        title = entry.title ?: "Unknown",
        artist = entry.artist ?: "Unknown Artist",
        thumbnailUrl = entry.thumbnailUrl
    )

/** Compact smart-mix tile for the Playlists tab's horizontal row. */
@Composable
private fun SmartMixChip(
    name: String,
    trackCount: Int,
    onClick: () -> Unit
) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.size(width = 104.dp, height = 64.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Text(
                text = "$trackCount ${if (trackCount == 1) "track" else "tracks"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Display name for a smart-mix id, falling back to [mixId]. */
private fun mixNameFor(mixId: String): String =
    SMART_MIXES.firstOrNull { it.first == mixId }?.second ?: mixId

/** One row in a smart-mix detail. */
@Composable
private fun MixSongRow(
    title: String,
    subtitle: String,
    artworkUri: String?,
    onPlay: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (artworkUri != null) {
                    AsyncImage(
                        model = artworkUri,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(40.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.size(8.dp))
            FilledTonalIconButton(onClick = onPlay) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play $title")
            }
        }
    }
}

/**
 * Detail view for a smart mix: header with the mix name, a prominent Play
 * button and a close action, followed by the entries the mix aggregates.
 */
@Composable
private fun MixSongsScreen(
    mixId: String,
    mixName: String,
    entries: List<ListeningHistory.Entry>,
    controller: PlaybackController?,
    notice: MutableState<String?>,
    onBack: () -> Unit,
    onPlay: (List<ListeningHistory.Entry>) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.Close, contentDescription = "Close")
            }
            Text(
                text = mixName,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
        // Spotify-style large play button: tapping a tile only opens this detail,
        // so this is the single obvious way to start the mix.
        Button(
            onClick = { if (entries.isNotEmpty()) onPlay(entries) },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(26.dp)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.size(8.dp))
            Text("Play", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "${entries.size} ${if (entries.size == 1) "song" else "songs"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        notice.value?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        if (entries.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text("Nothing in this mix")
                Spacer(Modifier.height(4.dp))
                Text("Listen to more music and the mix fills up")
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                entries.forEach { entry ->
                    MixSongRow(
                        title = entry.title ?: "Unknown",
                        subtitle = entry.artist ?: "Unknown artist",
                        artworkUri = entry.thumbnailUrl,
                        onPlay = {
                            controller?.let { c ->
                                if (c.connected) {
                                    c.controller?.setMediaItems(listOf(mediaItemForEntry(entry)))
                                    c.controller?.prepare()
                                    c.controller?.play()
                                }
                            }
                        }
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** The two synthetic playlists on the Playlists page (ex-nav-bar tabs). */
private enum class SyntheticPlaylistKind(val title: String) {
    DOWNLOADS("Downloads"),
    HISTORY("History")
}

/** Number of history rows listed in the History synthetic playlist. */
private const val HISTORY_LIST_LIMIT = 50

/** One synthetic playlist (Downloads / History) row above the user playlists. */
@Composable
private fun SyntheticPlaylistRow(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    count: Int,
    onClick: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = countTextFor(count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
        }
    }
}

/** "N songs" / "1 song" label used by the synthetic playlist rows. */
private fun countTextFor(count: Int): String =
    "$count ${if (count == 1) "song" else "songs"}"

/** A song entry shown in a synthetic playlist detail (mix, downloads, history). */
private data class SyntheticSong(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val isLocal: Boolean = false,
    val subtitle: String = ""
)

/**
 * Detail view for a synthetic playlist: a prominent Play FilledTonalButton
 * with the title, then the rows (downloads read their local file, history rows
 * play through the standard app:// path).
 */
@Composable
private fun SyntheticPlaylistScreen(
    kind: SyntheticPlaylistKind,
    app: CadenceApp,
    controller: PlaybackController?,
    notice: MutableState<String?>,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var songs by remember { mutableStateOf<List<SyntheticSong>>(emptyList()) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var pendingAddSong by remember { mutableStateOf<PlaylistSong?>(null) }
    var busy by remember { mutableStateOf(false) }
    val isDownloads = kind == SyntheticPlaylistKind.DOWNLOADS

    // Read the backing store off the main thread (both reads touch disk).
    LaunchedEffect(kind) {
        songs = withContext(Dispatchers.IO) {
            when (kind) {
                SyntheticPlaylistKind.DOWNLOADS -> app.downloadRepository.load().map { song ->
                    SyntheticSong(
                        id = song.id,
                        title = song.title,
                        artist = song.artist,
                        thumbnailUrl = song.thumbnailUrl,
                        isLocal = true,
                        subtitle = "${song.bytes / 1024 / 1024} MB"
                    )
                }
                SyntheticPlaylistKind.HISTORY -> app.history.recentEntries(HISTORY_LIST_LIMIT).map { entry ->
                    SyntheticSong(
                        id = entry.trackId,
                        title = entry.title ?: "Unknown",
                        artist = entry.artist ?: "Unknown artist",
                        thumbnailUrl = entry.thumbnailUrl
                    )
                }
            }
        }
    }

    val playAll: () -> Unit = {
        playSongs(songs, app, controller, notice, scope)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.Close, contentDescription = "Close")
            }
            Text(
                text = kind.title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
        FilledTonalButton(
            onClick = playAll,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(26.dp)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.size(8.dp))
            Text("Play", style = MaterialTheme.typography.titleMedium)
        }
        if (isDownloads) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { showCreatePlaylist = true },
                    modifier = Modifier.weight(1f),
                    enabled = songs.isNotEmpty() && !busy
                ) {
                    Text("Create playlist")
                }
                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val playlistSongs = withContext(Dispatchers.IO) {
                                app.downloadRepository.load().map { dl ->
                                    PlaylistSong(
                                        id = dl.id,
                                        title = dl.title,
                                        artist = dl.artist,
                                        thumbnailUrl = dl.thumbnailUrl,
                                        localUri = app.downloadRepository.localPath(dl.id)
                                    )
                                }
                            }
                            notice.value = downloadOnlineSongs(app, playlistSongs)
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = songs.isNotEmpty() && !busy
                ) {
                    Text(if (busy) "Downloading…" else "Download playlist")
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = countTextFor(songs.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        notice.value?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        if (songs.isEmpty()) {
            val hint = if (kind == SyntheticPlaylistKind.DOWNLOADS) {
                "Download songs from playlists to listen offline"
            } else {
                "Songs you play show up here"
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = if (kind == SyntheticPlaylistKind.DOWNLOADS) Icons.Default.ShoppingCart else Icons.Default.List,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("Nothing here yet")
                Spacer(Modifier.height(4.dp))
                Text(hint)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                songs.forEach { song ->
                    SyntheticSongRow(
                        song = song,
                        onPlay = { playSongs(listOf(song), app, controller, notice, scope) },
                        onAddToPlaylist = if (isDownloads) {
                            {
                                pendingAddSong = PlaylistSong(
                                    id = song.id,
                                    title = song.title,
                                    artist = song.artist,
                                    thumbnailUrl = song.thumbnailUrl,
                                    localUri = app.downloadRepository.localPath(song.id)
                                )
                            }
                        } else null
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showCreatePlaylist) {
        NewPlaylistDialog(
            name = newPlaylistName,
            onNameChange = { newPlaylistName = it },
            onCreate = {
                val name = newPlaylistName.trim()
                if (name.isEmpty()) return@NewPlaylistDialog
                showCreatePlaylist = false
                newPlaylistName = ""
                scope.launch {
                    val created = withContext(Dispatchers.IO) {
                        val playlistSongs = app.downloadRepository.load().map { dl ->
                            PlaylistSong(
                                id = dl.id,
                                title = dl.title,
                                artist = dl.artist,
                                thumbnailUrl = dl.thumbnailUrl,
                                localUri = app.downloadRepository.localPath(dl.id)
                            )
                        }
                        app.playlistRepository.create(name, playlistSongs)
                    }
                    notice.value = "Created \"${created.name}\" with ${created.songs.size} ${if (created.songs.size == 1) "song" else "songs"}"
                }
            },
            onCancel = { showCreatePlaylist = false }
        )
    }

    pendingAddSong?.let { song ->
        AddSongToPlaylistDialog(
            song = song,
            playlistRepository = app.playlistRepository,
            onAdded = { notice.value = "Added \"${song.title}\" to playlist" },
            onDismiss = { pendingAddSong = null }
        )
    }
}

/** One song row in a synthetic playlist detail. */
@Composable
private fun SyntheticSongRow(
    song: SyntheticSong,
    onPlay: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (song.thumbnailUrl != null) {
                    AsyncImage(
                        model = song.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(40.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                if (song.subtitle.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = song.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.size(8.dp))
            if (onAddToPlaylist != null) {
                IconButton(onClick = onAddToPlaylist) {
                    Icon(Icons.Default.Add, contentDescription = "Add ${song.title} to playlist")
                }
            }
            FilledTonalIconButton(onClick = onPlay) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play ${song.title}")
            }
        }
    }
}

/**
 * Queue [songs] on the player: local downloads play from their on-disk file
 * (DownloadRepository's own path), everything else through `app://<id>`.
 * Controller calls happen on the main thread.
 */
private fun playSongs(
    songs: List<SyntheticSong>,
    app: CadenceApp,
    controller: PlaybackController?,
    notice: MutableState<String?>,
    scope: kotlinx.coroutines.CoroutineScope
) {
    if (songs.isEmpty()) {
        notice.value = "Nothing to play here"
        return
    }
    val mediaController = if (controller != null && controller.connected) controller.controller else null
    if (mediaController == null) {
        notice.value = "Player not connected"
        return
    }
    scope.launch {
        val mediaItems = withContext(Dispatchers.IO) {
            // Persist the played list to the queue repo first (blocking IO), so the
            // Queue tab shows exactly what plays — the controller alone never touches
            // queue.json. Downloaded rows own their local file (local path, no
            // resolution needed); history rows play through app://<id>.
            app.queueRepository.replaceAll(
                songs.map { song ->
                    val localUri = if (song.isLocal) {
                        app.downloadRepository.localPath(song.id)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                    QueuedSong(
                        id = song.id,
                        title = song.title,
                        artist = song.artist,
                        durationMs = 0,
                        localUri = localUri,
                        needsResolution = localUri == null,
                        source = "youtube"
                    )
                },
                0,
                0L
            )
            songs.map { song -> mediaItemForSong(song, app) }
        }
        withContext(Dispatchers.Main) {
            mediaController.setMediaItems(mediaItems)
            mediaController.prepare()
            mediaController.play()
        }
        notice.value = "Playing ${songs.size} ${if (songs.size == 1) "track" else "tracks"}"
    }
}

/**
 * Media item for a synthetic playlist row, with artwork metadata. A local row plays
 * straight from its downloaded file when that file is on disk; anything else (an
 * offline song whose download vanished, or an online row) uses `app://<id>`.
 */
private fun mediaItemForSong(song: SyntheticSong, app: CadenceApp): MediaItem {
    val localFile = if (song.isLocal) {
        app.downloadRepository.localPath(song.id)?.let { java.io.File(it) }
    } else {
        null
    }
    return buildMediaItem(
        id = song.id,
        title = song.title,
        artist = song.artist,
        thumbnailUrl = song.thumbnailUrl,
        localFile = localFile
    )
}
