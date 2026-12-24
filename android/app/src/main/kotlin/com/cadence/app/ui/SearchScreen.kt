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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShoppingCart
import com.cadence.app.source.SearchHit
import androidx.compose.material3.CardDefaults
import coil.compose.AsyncImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import com.cadence.app.CadenceApp
import com.cadence.app.data.Artwork
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.buildMediaItem
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueueRepository
import com.cadence.app.playback.QueuedSong
import com.cadence.app.playback.QueueState
import com.cadence.app.playback.SongFilters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import androidx.compose.runtime.collectAsState

private const val NOTICE_DURATION_MS = 3000L

@Composable
fun SearchScreen(
    app: CadenceApp,
    controller: PlaybackController,
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    /** Null until the first search completes. */
    var hits by remember { mutableStateOf<List<SearchHit>?>(null) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    /** Bumped by the Search button so a search can be re-run on demand. */
    var searchTrigger by remember { mutableIntStateOf(0) }
    /** Filter selected by the type chips. */
    var selectedFilter by remember { mutableStateOf("All") }

    /**
     * Hits currently visible under the active type chip. Used when a result is
     * played so the queue starts with the tapped song (priority) and continues
     * with the other visible results.
     */
    val visibleHits: List<SearchHit> = when (selectedFilter) {
        "Songs" -> hits.orEmpty().filter { it.type == "Song" }
        "Videos" -> hits.orEmpty().filter { it.type == "Video" }
        "Playlists" -> hits.orEmpty().filter { it.type == "Playlist" }
        else -> hits.orEmpty()
    }

    // ── Search history ───────────────────────────────────────────────
    // Kept in a mutable state so the UI recomposes instantly when a query is
    // recorded or removed; disk persistence runs on IO.
    var history by remember { mutableStateOf(app.searchHistory.entries()) }
    // Tracks the last query written to history within the current search so the
    // debounced auto-search and the manual button don't record it twice.
    var lastRecordedQuery by remember { mutableStateOf<String?>(null) }

    // Playlist browsing sheet
    var openPlaylistHit by remember { mutableStateOf<SearchHit?>(null) }
    var playlistTracks by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var playlistLoading by remember { mutableStateOf(false) }
    var playlistError by remember { mutableStateOf<String?>(null) }
    // Playlist picker target: a search hit waiting to be added to a user playlist.
    var playlistTarget by remember { mutableStateOf<SearchHit?>(null) }
    // Track in-flight downloads: hitId -> progress (0.0f to 1.0f).
    // The flow is written on every progress callback (many times/sec); the UI
    // collects a debounced (~5Hz) copy so list rows recompose at most every 200ms.
    val downloadProgressFlow = remember { MutableStateFlow(emptyMap<String, Float>()) }
    val downloadProgress by remember {
        downloadProgressFlow.debounce(200L).distinctUntilChanged()
    }.collectAsState(initial = emptyMap())
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    // Auto-search with debounce: LaunchedEffect on query, delay 350ms, auto-search when length >= 2.
    // A new query (or a manual trigger) cancels the previous search automatically — never skip it,
    // otherwise typing more characters while a search is in flight leaves stale results.
    LaunchedEffect(query, searchTrigger) {
        if (query.isBlank() || query.length < 2) return@LaunchedEffect
        delay(350L)
        searching = true
        searchError = null
        // Record the query in history once per search (io), then refresh the list.
        if (lastRecordedQuery != query.trim()) {
            lastRecordedQuery = query.trim()
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { app.searchHistory.add(query) }
                }
                history = app.searchHistory.entries()
            }
        }
        val result = withContext(Dispatchers.IO) {
            runCatching { app.youtubeSearch.search(query) }
        }
        searching = false
        // Step aside once the (auto-)search settles: in landscape the soft keyboard
        // would otherwise leave the results list with no usable viewport.
        keyboardController?.hide()
        if (result.isSuccess) {
            val rawHits = result.getOrNull().orEmpty()
            // Apply global duration cap and near-duplicate title dedupe
            hits = SongFilters.filterAndDeduplicate(
                rawHits,
                getTitle = { it.title },
                getArtist = { it.artist },
                getDuration = { it.durationMs }
            )
        } else {
            hits = emptyList()
            val detail = result.exceptionOrNull()?.message
            searchError = detail?.ifEmpty { "Search failed" } ?: "Search failed"
        }
    }

    // Write-through: every rendered result remembers its cover art, so queue/history
    // rows for the same songs can be filled in later (offline too). Fire-and-forget
    // on IO — never blocks the UI, and a failed write changes nothing visible.
    LaunchedEffect(hits) {
        val current = hits ?: return@LaunchedEffect
        val pairs = current.mapNotNull { hit ->
            hit.thumbnailUrl?.takeIf { it.isNotBlank() }?.let { hit.id to it }
        }.toMap()
        if (pairs.isEmpty()) return@LaunchedEffect
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { app.thumbnailCache.putAll(pairs) }
            }
        }
    }

    // Manual Search button: re-run the debounced search for the current query.
    fun manualSearchTrigger() {
        searchTrigger++
    }

    // Auto-dismiss transient notice
    LaunchedEffect(notice) {
        notice?.let {
            delay(NOTICE_DURATION_MS)
            notice = null
        }
    }

    /** Build a playable MediaItem from a hit (shared by every play path). */
    fun mediaItemFor(hit: SearchHit): MediaItem =
        buildMediaItem(
            id = hit.id,
            title = hit.title,
            artist = hit.artist,
            thumbnailUrl = hit.thumbnailUrl
        )

    fun addToQueue(hit: SearchHit) {
        keyboardController?.hide()
        scope.launch {
            var added = false
            withContext(Dispatchers.IO) {
                added = runCatching { appendHitToQueue(app, hit) }.getOrDefault(false)
            }
            // Also append to the live player so the queue tab and the player agree.
            // Controller calls MUST happen on the main thread.
            if (added && controller.connected) {
                withContext(Dispatchers.Main) {
                    controller.controller?.addMediaItem(mediaItemFor(hit))
                }
            }
            notice = when {
                !added -> "Couldn't add to the queue"
                else -> "Added \"${hit.title}\" to the queue"
            }
        }
    }

    fun playHit(hit: SearchHit) {
        keyboardController?.hide()
        // The tapped song leads; the other visible search results follow it in
        // their on-screen order. Only playable types are queued (no playlists).
        val ordered = buildList {
            add(hit)
            visibleHits.forEach { candidate ->
                if (candidate.id != hit.id && candidate.type in setOf("Song", "Video")) {
                    add(candidate)
                }
            }
        }.distinctBy { it.id }
        scope.launch {
            // Persist the played list to the queue repo first (blocking IO), so the
            // queue tab matches what plays. Appending instead would re-save the OLD
            // queue state plus the song — stale items, index never moves.
            withContext(Dispatchers.IO) {
                runCatching {
                    app.queueRepository.replaceAll(
                        ordered.map { h ->
                            QueuedSong(
                                id = h.id,
                                title = h.title,
                                artist = h.artist,
                                durationMs = h.durationMs,
                                localUri = null,
                                needsResolution = true,
                                source = "youtube"
                            )
                        },
                        0,
                        0L
                    )
                }
            }
            if (controller.connected) {
                // Controller calls MUST happen on the main thread.
                withContext(Dispatchers.Main) {
                    controller.controller?.setMediaItems(ordered.map { mediaItemFor(it) })
                    controller.controller?.prepare()
                    controller.controller?.play()
                }
                notice = "Now playing \"${hit.title}\""
            } else {
                notice = "Player not connected — added to queue only"
            }
        }
    }

    /** Queue several hits at once and start the first one. */
    fun playHits(allHits: List<SearchHit>, playlistName: String? = null) {
        if (allHits.isEmpty()) return
        keyboardController?.hide()
        scope.launch {
            // Persist the full played list to the queue repo first (blocking IO) so
            // the queue tab shows exactly this play-all queue.
            withContext(Dispatchers.IO) {
                runCatching {
                    val queuedSongs = allHits.map { hit ->
                        QueuedSong(
                            id = hit.id,
                            title = hit.title,
                            artist = hit.artist,
                            durationMs = hit.durationMs,
                            localUri = null,
                            needsResolution = true,
                            source = "youtube",
                            playlistName = playlistName
                        )
                    }
                    app.queueRepository.replaceAll(queuedSongs, 0, 0L)
                }
            }
            if (controller.connected) {
                // Controller calls MUST happen on the main thread.
                withContext(Dispatchers.Main) {
                    controller.controller?.setMediaItems(allHits.map {
                        buildMediaItem(
                            id = it.id,
                            title = it.title,
                            artist = it.artist,
                            thumbnailUrl = it.thumbnailUrl,
                            playlistName = playlistName
                        )
                    })
                    controller.controller?.prepare()
                    controller.controller?.play()
                }
                notice = "Now playing \"${allHits.first().title}\""
            } else {
                notice = "Player not connected — added to queue only"
            }
        }
    }

    /** Open a playlist sheet: browse its tracks with InnerTube. */
    fun openPlaylist(hit: SearchHit) {
        openPlaylistHit = hit
        playlistTracks = emptyList()
        playlistError = null
        playlistLoading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.youtubeSearch.browsePlaylist(hit.id) }
            }
            playlistLoading = false
            result.onSuccess { tracks ->
                // Apply global duration cap and near-duplicate title dedupe
                playlistTracks = SongFilters.filterAndDeduplicate(
                    tracks,
                    getTitle = { it.title },
                    getArtist = { it.artist },
                    getDuration = { it.durationMs }
                )
                if (playlistTracks.isEmpty()) playlistError = "No tracks found"
            }.onFailure { error ->
                playlistError = error.message?.ifEmpty { "Couldn't load playlist" } ?: "Couldn't load playlist"
            }
        }
    }

    /**
     * Saves the browsed YouTube playlist as a user playlist with its tracks and
     * cover, so it appears under Playlists and can be played offline later.
     * Re-saving the same YouTube playlist returns the existing one (no duplicates).
     */
    fun savePlaylist(hit: SearchHit, tracks: List<SearchHit>): com.cadence.app.data.Playlist? {
        if (tracks.isEmpty()) {
            notice = "No tracks to save"
            return null
        }
        val songs = tracks.map { t ->
            com.cadence.app.data.PlaylistSong(
                id = t.id,
                title = t.title,
                artist = t.artist,
                thumbnailUrl = t.thumbnailUrl,
                durationMs = t.durationMs,
                localUri = null,
                source = "youtube"
            )
        }
        return runCatching {
            val existing = app.playlistRepository.findByExternalId(hit.id)
            if (existing != null) {
                notice = "Playlist \"${existing.name}\" is already saved"
                existing
            } else {
                val saved = app.playlistRepository.create(
                    name = hit.title,
                    songs = songs,
                    coverUri = hit.thumbnailUrl,
                    externalId = hit.id
                )
                notice = "Saved \"${saved.name}\" (${songs.size} songs)"
                saved
            }
        }.getOrElse {
            notice = "Couldn't save playlist"
            null
        }
    }

    /** Saves the browsed playlist and downloads every track for offline playback. */
    fun downloadPlaylist(hit: SearchHit, tracks: List<SearchHit>) {
        keyboardController?.hide()
        scope.launch {
            val saved = withContext(Dispatchers.IO) { savePlaylist(hit, tracks) }
            if (saved == null) return@launch
            val todo = tracks.filterNot { app.downloadRepository.isDownloaded(it.id) }
            if (todo.isEmpty()) {
                notice = "All songs in \"${saved.name}\" are already downloaded"
                return@launch
            }
            notice = "Downloading ${todo.size} songs from \"${saved.name}\"…"
            var done = 0
            var failed = 0
            withContext(Dispatchers.IO) {
                for (track in todo) {
                    val result = runCatching { app.resolver.resolve(track.id) }.getOrNull()
                    if (result is com.cadence.app.playback.ResilientStreamResolver.ResolverResult.Success) {
                        downloadProgressFlow.value = downloadProgressFlow.value + (track.id to 0f)
                        val downloaded = app.downloadRepository.download(
                            com.cadence.app.data.PlaylistSong(
                                id = track.id,
                                title = track.title,
                                artist = track.artist,
                                thumbnailUrl = track.thumbnailUrl,
                                durationMs = track.durationMs
                            ),
                            result.url,
                            result.headers,
                            onProgress = { bytes, total ->
                                val p = if (total > 0) bytes.toFloat() / total else 0f
                                downloadProgressFlow.value = downloadProgressFlow.value + (track.id to p.coerceIn(0f, 1f))
                            }
                        )
                        downloadProgressFlow.value = downloadProgressFlow.value - track.id
                        if (downloaded != null) done++ else failed++
                    } else {
                        failed++
                    }
                }
            }
            notice = "Downloaded $done of ${todo.size} songs" +
                if (failed > 0) " ($failed failed)" else ""
        }
    }

    fun downloadHit(hit: SearchHit) {
        keyboardController?.hide()
        // Mark this hit as downloading with 0% progress
        val current = downloadProgressFlow.value
        downloadProgressFlow.value = current + (hit.id to 0f)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val result = app.resolver.resolve(hit.id)
                    if (result is com.cadence.app.playback.ResilientStreamResolver.ResolverResult.Success) {
                        val downloaded = app.downloadRepository.download(
                            PlaylistSong(
                                id = hit.id,
                                title = hit.title,
                                artist = hit.artist,
                                thumbnailUrl = hit.thumbnailUrl,
                                durationMs = 0,
                                localUri = null
                            ),
                            result.url,
                            result.headers,
                            onProgress = { downloadedBytes, totalBytes ->
                                val progress = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes) else 0f
                                downloadProgressFlow.value = downloadProgressFlow.value + (hit.id to progress.coerceIn(0f, 1f))
                            }
                        )
                        if (downloaded != null) {
                            val sizeMb = downloaded.bytes / (1024 * 1024)
                            notice = "Downloaded \"${downloaded.title}\" (${sizeMb} MB)"
                        } else {
                            notice = "Failed to download \"${hit.title}\""
                        }
                    } else {
                        notice = "Failed to resolve \"${hit.title}\""
                    }
                }
            } catch (e: Exception) {
                val msg = "Download error: ${e.javaClass.simpleName}: ${e.message}"
                notice = msg
            } finally {
                // Remove from in-flight tracking
                val current = downloadProgressFlow.value
                downloadProgressFlow.value = current - hit.id
            }
        }
    }

    // Fixed header: the search field and type filters stay visible even in
    // landscape, where the list viewport is only ~130dp tall.
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search songs or artists") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Button(
                onClick = { manualSearchTrigger() },
                enabled = query.isNotBlank() && !searching
            ) {
                Text("Search")
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("All", "Songs", "Videos", "Playlists").forEach { label ->
                FilterChip(
                    selected = selectedFilter == label,
                    onClick = { selectedFilter = label },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

        val currentHits = hits

        // Show in-flight download progress notice
        val downloadingEntry = downloadProgress.entries.firstOrNull()
        val downloadingNotice = downloadingEntry?.let { entry ->
            val hit = currentHits?.firstOrNull { it.id == entry.key }
            hit?.let { "Downloading \"${it.title}\"… ${(entry.value * 100).toInt()}%" }
        }

        (downloadingNotice ?: notice)?.let { message ->
            item {
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        if (currentHits == null && query.isNotBlank() && query.length < 2) {
            item {
                Text(
                    text = "Type at least 2 characters",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ── Recent searches (shown when the field is empty) ──────────
        if (query.isBlank() && history.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent searches",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.searchHistory.clear() }
                                history = emptyList()
                            }
                        }
                    ) {
                        Text("Clear all")
                    }
                }
            }
            items(history, key = { "history_${it.query}" }) { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        text = entry.query,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                query = entry.query
                                lastRecordedQuery = null
                                manualSearchTrigger()
                            }
                    )
                    IconButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.searchHistory.remove(entry.query) }
                                history = app.searchHistory.entries()
                            }
                        }
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Remove ${entry.query}",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        if (currentHits != null) {
            item {
                Text(
                    text = "Results",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
            }


            if (searching) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.size(12.dp))
                        Text(
                            text = "Searching…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            searchError?.let { message ->
                item {
                    SearchErrorCard(message)
                }
            }

            if (currentHits.isEmpty()) {
                item {
                    Text(
                        text = "No results for \"${query}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Group hits by type in stable order: Songs → Videos → Playlists → Albums
                val songs = currentHits.filter { it.type == "Song" }
                val videos = currentHits.filter { it.type == "Video" }
                val playlists = currentHits.filter { it.type == "Playlist" }
                val albums = currentHits.filter { it.type == "Album" }
                val others = currentHits.filter { it.type !in listOf("Song", "Video", "Playlist", "Album") }

                // Apply filter if not "All"
                val filteredHits = if (selectedFilter == "All") currentHits else {
                    when (selectedFilter) {
                        "Songs" -> songs
                        "Videos" -> videos
                        "Playlists" -> playlists
                        else -> emptyList()
                    }
                }

                // Only show section headers when showing all results
                if (selectedFilter == "All") {
                    fun sectionHeader(label: String) = item {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (songs.isNotEmpty()) {
                        sectionHeader("Songs")
                        items(songs, key = { it.id }) { hit ->
                            SearchHitCardWithProgress(
                                hit = hit,
                                downloadProgress = downloadProgress,
                                onAdd = { addToQueue(hit) },
                                onPlay = { playHit(hit) },
                                onDownload = { downloadHit(hit) },
                                onOpenPlaylist = { openPlaylist(hit) },
                                onAddToPlaylist = { playlistTarget = hit }
                            )
                        }
                    }
                    if (videos.isNotEmpty()) {
                        sectionHeader("Videos")
                        items(videos, key = { it.id }) { hit ->
                            SearchHitCardWithProgress(
                                hit = hit,
                                downloadProgress = downloadProgress,
                                onAdd = { addToQueue(hit) },
                                onPlay = { playHit(hit) },
                                onDownload = { downloadHit(hit) },
                                onOpenPlaylist = { openPlaylist(hit) },
                                onAddToPlaylist = { playlistTarget = hit }
                            )
                        }
                    }
                    if (playlists.isNotEmpty()) {
                        sectionHeader("Playlists")
                        items(playlists, key = { it.id }) { hit ->
                            SearchHitCardWithProgress(
                                hit = hit,
                                downloadProgress = downloadProgress,
                                onAdd = { addToQueue(hit) },
                                onPlay = { playHit(hit) },
                                onDownload = { downloadHit(hit) },
                                onOpenPlaylist = { openPlaylist(hit) },
                                onAddToPlaylist = { playlistTarget = hit }
                            )
                        }
                    }
                    if (albums.isNotEmpty()) {
                        sectionHeader("Albums")
                        items(albums, key = { it.id }) { hit ->
                            SearchHitCardWithProgress(
                                hit = hit,
                                downloadProgress = downloadProgress,
                                onAdd = { addToQueue(hit) },
                                onPlay = { playHit(hit) },
                                onDownload = { downloadHit(hit) },
                                onOpenPlaylist = { openPlaylist(hit) },
                                onAddToPlaylist = { playlistTarget = hit }
                            )
                        }
                    }
                    if (others.isNotEmpty()) {
                        sectionHeader("Others")
                        items(others, key = { it.id }) { hit ->
                            SearchHitCardWithProgress(
                                hit = hit,
                                downloadProgress = downloadProgress,
                                onAdd = { addToQueue(hit) },
                                onPlay = { playHit(hit) },
                                onDownload = { downloadHit(hit) },
                                onOpenPlaylist = { openPlaylist(hit) },
                                onAddToPlaylist = { playlistTarget = hit }
                            )
                        }
                    }
                } else {
                    // Show filtered results without section headers
                    items(filteredHits, key = { it.id }) { hit ->
                        SearchHitCardWithProgress(
                            hit = hit,
                            downloadProgress = downloadProgress,
                            onAdd = { addToQueue(hit) },
                            onPlay = { playHit(hit) },
                            onDownload = { downloadHit(hit) },
                            onOpenPlaylist = { openPlaylist(hit) },
                            onAddToPlaylist = { playlistTarget = hit }
                        )
                    }
                }
            }
        }
    }

    // Playlist contents sheet
    val sheetHit = openPlaylistHit
    if (sheetHit != null) {
        AlertDialog(
            onDismissRequest = { openPlaylistHit = null },
            title = { Text(sheetHit.title) },
            text = {
                when {
                    playlistLoading -> Text("Loading tracks…")
                    playlistError != null -> Text(playlistError!!)
                    else -> LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                TextButton(onClick = { playHits(playlistTracks, sheetHit.title); openPlaylistHit = null }) {
                                    Text("Play all")
                                }
                                TextButton(onClick = {
                                    savePlaylist(sheetHit, playlistTracks)
                                }) {
                                    Text("Save")
                                }
                                TextButton(onClick = {
                                    downloadPlaylist(sheetHit, playlistTracks)
                                }) {
                                    Text("Download")
                                }
                            }
                        }
                        playlistTracks.forEach { track ->
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(track.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    TextButton(onClick = { playHit(track); openPlaylistHit = null }) {
                                        Text("Play")
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { openPlaylistHit = null }) { Text("Close") }
            }
        )
    }

    // Add-to-playlist picker for a search hit
    val pendingPlaylistTarget = playlistTarget
    if (pendingPlaylistTarget != null) {
        AddToPlaylistDialog(
            hit = pendingPlaylistTarget,
            playlistRepository = app.playlistRepository,
            onAdded = { playlistName ->
                playlistTarget = null
                notice = "Added to $playlistName"
            },
            onDismiss = { playlistTarget = null }
        )
    }
}

/** Reads progress for a single hit and delegates to SearchHitCard. */
@Composable
private fun SearchHitCardWithProgress(
    hit: SearchHit,
    downloadProgress: Map<String, Float>,
    onAdd: () -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onOpenPlaylist: (SearchHit) -> Unit = {},
    onAddToPlaylist: () -> Unit = {}
) {
    val progress = downloadProgress[hit.id]
    SearchHitCard(
        hit = hit,
        progress = progress,
        onAdd = onAdd,
        onPlay = onPlay,
        onDownload = onDownload,
        onOpenPlaylist = onOpenPlaylist,
        onAddToPlaylist = onAddToPlaylist
    )
}

/** One search result card. */
@Composable
private fun SearchHitCard(
    hit: SearchHit,
    progress: Float? = null,
    onAdd: () -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onOpenPlaylist: (SearchHit) -> Unit = {},
    onAddToPlaylist: () -> Unit = {}
) {
    val isDownloading = progress != null
    val percentText = if (isDownloading) "${(progress * 100).toInt()}%" else "Download"
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = { if (hit.type == "Playlist") onOpenPlaylist(hit) }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center) {
                    // Search hits carry their own url; a YouTube id is enough to
                    // derive one when it is somehow missing.
                    Artwork.resolve(hit.id, hit.thumbnailUrl) { null }?.let { url ->
                        AsyncImage(
                            model = url,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp))
                        )
                    }
                    // No icon placeholder — plain colored square when there is no artwork
                }
                Spacer(Modifier.size(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = hit.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = hit.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hit.type == "Playlist") {
                    // Playlist card: tap opens its track list (no direct play/download actions)
                    Text(
                        text = "Playlist",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    OutlinedButton(onClick = onAdd) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text("Add")
                    }
                    OutlinedButton(onClick = onPlay) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text("Play")
                    }
                    OutlinedButton(
                        onClick = onDownload,
                        enabled = !isDownloading
                    ) {
                        Icon(Icons.Default.ShoppingCart, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(percentText)
                    }
                    OutlinedButton(onClick = onAddToPlaylist) {
                        Icon(
                            Icons.Default.List,
                            contentDescription = "Add to playlist",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

/** Error card shown when the search backend is unreachable or fails. */
@Composable
private fun SearchErrorCard(message: String) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Search failed",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

/** Private: append hit to queue. */
private fun appendHitToQueue(app: CadenceApp, hit: SearchHit): Boolean {
    val repo: QueueRepository = app.queueRepository
    val loaded = repo.load()
    val state = loaded?.first ?: QueueState()
    val songs = loaded?.second ?: emptyList()
    val song = QueuedSong(
        id = hit.id,
        title = hit.title,
        artist = hit.artist,
        durationMs = 0,
        localUri = null,
        needsResolution = true
    )
    val alreadyQueued = songs.any { it.id == hit.id }
    repo.save(state, if (alreadyQueued) songs else songs + song)
    return !alreadyQueued
}

/**
 * Picker that adds [hit] to an existing user playlist. Playlists are loaded off the
 * main thread; tapping a row persists the song via [PlaylistRepository.addSong] on IO,
 * dismisses and reports the playlist name so a notice can be shown. Cancel just closes.
 */
@Composable
private fun AddToPlaylistDialog(
    hit: SearchHit,
    playlistRepository: PlaylistRepository,
    onAdded: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        playlists = withContext(Dispatchers.IO) {
            runCatching { playlistRepository.load() }.getOrDefault(emptyList())
        }
        loading = false
    }

    val addTo: (Playlist) -> Unit = { playlist ->
        scope.launch {
            withContext(Dispatchers.IO) {
                playlistRepository.addSong(
                    playlist.id,
                    PlaylistSong(
                        id = hit.id,
                        title = hit.title,
                        artist = hit.artist,
                        thumbnailUrl = hit.thumbnailUrl,
                        durationMs = 0,
                        localUri = null,
                        source = "youtube"
                    )
                )
            }
            onAdded(playlist.name)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                when {
                    loading -> Text("Loading playlists…")
                    playlists.isEmpty() -> Text("No playlists yet — create one in Playlists")
                    else -> playlists.forEach { playlist ->
                        val count = playlist.songs.size
                        TextButton(onClick = { addTo(playlist) }) {
                            Text(
                                text = "${playlist.name} — $count ${if (count == 1) "song" else "songs"}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
