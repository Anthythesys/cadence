package com.cadence.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cadence.app.CadenceApp
import com.cadence.app.data.Artwork
import com.cadence.app.data.DownloadRepository
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.buildMediaItem
import com.cadence.app.playback.QueuedSong
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueueRepository
import com.cadence.app.playback.QueueState
import com.cadence.app.source.LocalMusicSource
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Queue tab: a live view over the persisted queue (playback/QueueRepository).
 *
 * The songs and playhead come from the repository's [QueueRepository.queueState] StateFlow
 * (collected with [collectAsState]): every mutation — play / remove / move / clear /
 * enqueue, including player Next / auto-advance — flows through the repository's write
 * funnel and re-renders this tab while it stays composed, so the "Now playing" row can no
 * longer freeze. [refreshSignal] and the ON_RESUME load only drive the derived snapshots
 * (downloads index, thumbnails); disk access stays off the main thread ([Dispatchers.IO]).
 *
 * Rows are grouped by the persisted queue index:
 * - "Now playing" — the item at [QueueState.index], highlighted,
 * - "Next up" — the items after it, in order,
 * - "Played" — the items before it, dimmed, behind a collapsible header.
 */
@Composable
fun LibraryScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val downloadRepository: DownloadRepository = app.downloadRepository
    val playlistRepository: PlaylistRepository = app.playlistRepository

    // Queue data (songs + playhead) comes from the repository's observable queue: every
    // mutation goes through the repository's write funnel, so the "Now playing" row tracks
    // the player even while the tab stays composed. Null/empty until the first load below.
    val queueSnapshot by app.queueRepository.queueState.collectAsState()
    val songs = queueSnapshot?.second ?: emptyList()
    val currentIndex = queueSnapshot?.let { (state, list) ->
        if (list.isEmpty()) -1 else state.index.coerceIn(0, list.lastIndex)
    } ?: -1
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var addSongToPlaylist by remember { mutableStateOf<QueuedSong?>(null) }
    var scanTrigger by remember { mutableIntStateOf(0) }
    var scanAfterPermission by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<QueuedSong?>(null) }
    var playedExpanded by remember { mutableStateOf(false) }

    // Bumped after queue mutations (and on ON_RESUME): re-derives the downloads-index and
    // thumbnail snapshots from disk. The queue data itself no longer re-reads on this
    // signal — it comes from the repository's StateFlow (see queueSnapshot above).
    var refreshSignal by remember { mutableIntStateOf(0) }

    /** Re-derive the downloads/thumbnail snapshots after a queue mutation. */
    fun refresh() {
        refreshSignal++
    }

    // Initial load once while composed: reads the persisted queue off the main thread, and
    // load() feeds the repository's queueState flow — the same source the tab renders from.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { app.queueRepository.load() } }
    }

    // Keep the queue fresh whenever the screen returns to the foreground (tab switch / OAuth
    // round-trip), mirroring the ON_RESUME observer pattern used by SettingsScreen.
    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        if (activity == null) {
            onDispose {}
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    // Refresh the derived snapshots, and re-read the persisted queue so
                    // external changes (e.g. the player advanced elsewhere) reach the tab:
                    // load() feeds the queueState flow that renders this screen.
                    refresh()
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { app.queueRepository.load() } }
                    }
                }
            }
            activity.lifecycle.addObserver(observer)
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scanAfterPermission = true
        } else {
            scanMessage = "Permission denied — grant “Read audio” permission to scan local music."
        }
    }

    // Precompute downloaded IDs off the main thread to avoid per-row File.exists() in composition
    val downloadedIds by produceState<Set<String>>(emptySet(), refreshSignal) {
        value = withContext(Dispatchers.IO) {
            runCatching { downloadRepository.load().map { it.id }.toSet() }.getOrDefault(emptySet())
        }
    }

    // Same idea for covers: the queue carries no artwork of its own, so snapshot
    // the persisted id -> url map once per refresh instead of reading the file per row.
    val thumbnailUrls by produceState<Map<String, String>>(emptyMap(), refreshSignal) {
        value = withContext(Dispatchers.IO) {
            runCatching { app.thumbnailCache.entries() }.getOrDefault(emptyMap())
        }
    }

    LaunchedEffect(scanAfterPermission) {
        if (scanAfterPermission) {
            scanAfterPermission = false
            scanTrigger++
        }
    }

    LaunchedEffect(scanTrigger) {
        if (scanTrigger == 0) return@LaunchedEffect
        scanning = true
        scanMessage = null
        val outcome = withContext(Dispatchers.IO) {
            runCatching { scanLocalMusic(context, app.queueRepository) }
        }
        scanning = false
        scanMessage = if (outcome.isSuccess) {
            outcome.getOrThrow().second
        } else {
            "Scan failed: ${outcome.exceptionOrNull()?.message ?: "unknown error"}"
        }
        // Scan appended to the persisted queue — re-read it so the UI mirrors the file.
        refresh()
    }

    LaunchedEffect(removeTarget) {
        val target = removeTarget ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.remove(target.id) }
        }
        removeTarget = null
        scanMessage = "Removed “${target.title}” from the queue."
        refresh()
    }

    /** Clears the persisted queue, stops playback and empties the player's playlist. */
    fun clearQueue() {
        confirmClear = false
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { app.queueRepository.clear() } }
            // MediaController calls must run on the main thread.
            withContext(Dispatchers.Main) {
                controller?.controller?.let { ctrl ->
                    ctrl.stop()
                    ctrl.clearMediaItems()
                }
            }
            scanMessage = "Queue cleared."
            refresh()
        }
    }

    /** Plays [song] at its own index while keeping the rest of the queue in the player. */
    fun playQueued(song: QueuedSong) {
        playQueuedSong(songs, songs.indexOfFirst { it.id == song.id }, controller, scope)
    }

    fun requestAddToPlaylist(song: QueuedSong) {
        addSongToPlaylist = song
    }

    fun requestRemove(song: QueuedSong) {
        removeTarget = song
    }

    fun togglePlayedSection() {
        playedExpanded = !playedExpanded
    }

    /** Toggle the playable-position up/down enabled state for a row. */
    fun canMoveUp(song: QueuedSong): Boolean = songs.indexOfFirst { it.id == song.id } > 0

    fun canMoveDown(song: QueuedSong): Boolean {
        val idx = songs.indexOfFirst { it.id == song.id }
        return idx >= 0 && idx < songs.lastIndex
    }

    // ── Section slices derived from the persisted queue index ─────────────────
    val inRange = currentIndex in 0 until songs.size
    val nowPlaying = if (inRange) listOf(songs[currentIndex]) else emptyList()
    val nextUp = if (inRange) songs.drop(currentIndex + 1) else songs
    val played = if (inRange) songs.take(currentIndex) else emptyList()

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "queue_header") {
            Column {
                Text(
                    text = "Queued tracks (${songs.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        if (songs.isEmpty()) {
            item(key = "queue_empty") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.List,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Your queue is empty",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Scan your local library above to add tracks, or pick " +
                            "recommendations on the Home tab.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            // ── Now playing ───────────────────────────────────────────────
            if (nowPlaying.isNotEmpty()) {
                item(key = "section_now_playing") {
                    SectionHeader(
                        title = "Now playing",
                        subtitle = "Playing now",
                        accent = true
                    )
                }
                item(key = "now_${nowPlaying[0].id}") {
                    QueuedSongCard(
                        song = nowPlaying[0],
                        downloadedIds = downloadedIds,
                        thumbnailUrls = thumbnailUrls,
                        isCurrent = true,
                        dimmed = false,
                        canMoveUp = canMoveUp(nowPlaying[0]),
                        canMoveDown = canMoveDown(nowPlaying[0]),
                        onAddToPlaylist = { row -> requestAddToPlaylist(row) },
                        onPlay = { row -> playQueued(row) },
                        onRemove = { row -> requestRemove(row) },
                        onMoveUp = { moveQueuedSong(nowPlaying[0].id, scope, app) { refresh() } },
                        onMoveDown = { moveQueuedSong(nowPlaying[0].id, scope, app, down = true) { refresh() } }
                    )
                }
            }

            // ── Next up (queue order preserved) ───────────────────────────
            if (nextUp.isNotEmpty()) {
                item(key = "section_next_up") {
                    SectionHeader(title = "Next up", subtitle = "${nextUp.size} tracks")
                }
                items(nextUp, key = { "next_${it.id}" }) { song ->
                    QueuedSongCard(
                        song = song,
                        downloadedIds = downloadedIds,
                        thumbnailUrls = thumbnailUrls,
                        isCurrent = false,
                        dimmed = false,
                        canMoveUp = canMoveUp(song),
                        canMoveDown = canMoveDown(song),
                        onAddToPlaylist = { row -> requestAddToPlaylist(row) },
                        onPlay = { row -> playQueued(row) },
                        onRemove = { row -> requestRemove(row) },
                        onMoveUp = { moveQueuedSong(song.id, scope, app) { refresh() } },
                        onMoveDown = { moveQueuedSong(song.id, scope, app, down = true) { refresh() } }
                    )
                }
            }

            // ── Played (collapsed by default) ─────────────────────────────
            if (played.isNotEmpty()) {
                item(key = "section_played") {
                    SectionHeader(
                        title = "Played (${played.size})",
                        subtitle = if (playedExpanded) "Hide" else "Show",
                        expanded = playedExpanded,
                        onClick = { togglePlayedSection() }
                    )
                }
                if (playedExpanded) {
                    items(played, key = { "played_${it.id}" }) { song ->
                        QueuedSongCard(
                            song = song,
                            downloadedIds = downloadedIds,
                            thumbnailUrls = thumbnailUrls,
                            isCurrent = false,
                            dimmed = true,
                            canMoveUp = canMoveUp(song),
                            canMoveDown = canMoveDown(song),
                            onAddToPlaylist = { row -> requestAddToPlaylist(row) },
                            onPlay = { row -> playQueued(row) },
                            onRemove = { row -> requestRemove(row) },
                            onMoveUp = { moveQueuedSong(song.id, scope, app) { refresh() } },
                            onMoveDown = { moveQueuedSong(song.id, scope, app, down = true) { refresh() } }
                        )
                    }
                }
            }
        }

        val needsRuntimePermission = Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) !=
            PackageManager.PERMISSION_GRANTED

        item(key = "scan_local") {
            FilledTonalButton(
                onClick = {
                    if (needsRuntimePermission) {
                        permissionLauncher.launch(Manifest.permission.READ_MEDIA_AUDIO)
                    } else {
                        scanTrigger++
                    }
                },
                enabled = !scanning,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (scanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.size(8.dp))
                }
                Text(if (scanning) "Scanning local music…" else "Scan local music")
            }
        }

        scanMessage?.let { message ->
            item(key = "scan_message") {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (message.contains("denied", ignoreCase = true) ||
                        message.contains("failed", ignoreCase = true)
                    ) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "queue_actions") {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = { confirmClear = true },
                    enabled = songs.isNotEmpty()
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text("Clear queue")
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear queue?") },
            text = {
                Text("This removes all ${songs.size} queued tracks. This can't be undone.")
            },
            confirmButton = {
                TextButton(onClick = { clearQueue() }) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (addSongToPlaylist != null) {
        AddToPlaylistDialog(
            song = addSongToPlaylist!!,
            playlistRepository = playlistRepository,
            onDismiss = { addSongToPlaylist = null }
        )
    }
}

/** Section header; the "Played" header is tappable to expand/collapse its rows. */
@Composable
private fun SectionHeader(
    title: String,
    subtitle: String? = null,
    accent: Boolean = false,
    expanded: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = if (accent) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = if (onClick != null) Modifier.weight(1f) else Modifier
        )
        if (onClick != null) {
            Spacer(Modifier.size(4.dp))
            Text(
                text = subtitle ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp
                else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        } else if (subtitle != null) {
            Spacer(Modifier.size(8.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (accent) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Move a queued track one place (towards the start when [down] is false) in the persisted
 * queue. Runs off the main thread and reports the new order back to [onDone].
 */
private fun moveQueuedSong(
    id: String,
    scope: CoroutineScope,
    app: CadenceApp,
    down: Boolean = false,
    onDone: () -> Unit = {}
) {
    scope.launch {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.load() }.getOrNull()
        } ?: return@launch
        val list = loaded.second
        val from = list.indexOfFirst { it.id == id }
        val to = from + if (down) 1 else -1
        if (from < 0 || to < 0 || to >= list.size) return@launch
        withContext(Dispatchers.IO) { runCatching { app.queueRepository.move(from, to) } }
        onDone()
    }
}

/**
 * Build the media item for a queued song: local file if present, else `app://`.
 *
 * Returns null when the song has no id: `app://` with an empty host is unresolvable, so
 * handing such an item to the player would fail the whole session. Callers must drop
 * nulls instead of enqueuing them.
 */
private fun mediaItemFor(song: QueuedSong): MediaItem? {
    if (song.id.isBlank()) {
        Log.w("library", "Skipped a track with no id: “${song.title}”")
        return null
    }
    val localFile = song.localUri?.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
    // Artwork rides along with the item so the player (and the persistence in
    // CadencePlayerService) keeps the queue's thumbnails across restarts.
    return buildMediaItem(
        id = song.id,
        title = song.title,
        artist = song.artist,
        thumbnailUrl = song.thumbnailUrl,
        localFile = localFile
    )
}

/**
 * Play a queued song through the shared player: the whole visible queue is handed to the
 * player with the tapped track as the start index, so the rest of the queue keeps playing
 * afterwards. MediaController calls run on the main thread.
 */
private fun playQueuedSong(
    songs: List<QueuedSong>,
    startIndex: Int,
    controller: PlaybackController?,
    scope: CoroutineScope
) {
    val mediaController = controller?.controller ?: return
    scope.launch {
        // Songs recorded without a media id build an `app://` URI with an empty host,
        // which cannot be resolved — drop them (and log the notice) so one malformed row
        // can never break the session.
        val playable = songs.filter { it.id.isNotBlank() }
        if (playable.size != songs.size) {
            Log.w(
                "library",
                "Skipped a track with no id (${songs.size - playable.size} row(s) dropped)"
            )
        }
        val items = withContext(Dispatchers.IO) { playable.mapNotNull { mediaItemFor(it) } }
        if (items.isEmpty()) return@launch
        // Keep the tapped row playable after the filter: its new index is the number of
        // playable songs that precede it.
        val oldIndex = startIndex.takeIf { it >= 0 } ?: 0
        val safeIndex = songs.take(oldIndex).count { it.id.isNotBlank() }
            .coerceIn(0, items.lastIndex)
        withContext(Dispatchers.Main) {
            mediaController.setMediaItems(items, safeIndex, 0L)
            mediaController.prepare()
            mediaController.play()
        }
    }
}

/**
 * Queued song card with an "Offline" badge from [downloadedIds], the now-playing highlight
 * and row actions: play, add to playlist, remove and reorder.
 */
@Composable
private fun QueuedSongCard(
    song: QueuedSong,
    downloadedIds: Set<String>,
    thumbnailUrls: Map<String, String> = emptyMap(),
    isCurrent: Boolean,
    dimmed: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onAddToPlaylist: (QueuedSong) -> Unit,
    onPlay: (QueuedSong) -> Unit = {},
    onRemove: (QueuedSong) -> Unit = {},
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {}
) {
    val downloaded = song.id in downloadedIds
    val offline = song.needsResolution
    val containerColor = when {
        isCurrent -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.6f else 1f),
        colors = CardDefaults.elevatedCardColors(containerColor = containerColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                // Cover from the queue itself, else the best sighting in the cache.
                val artworkUrl = Artwork.resolve(song.id, song.thumbnailUrl) { id -> thumbnailUrls[id] }
                artworkUrl?.let { url ->
                    AsyncImage(
                        model = url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    )
                }
                // No icon placeholder — plain colored square when there is no artwork
            }
            Spacer(Modifier.size(12.dp))
            // Guaranteed floor for the title so a narrow (portrait) card can never collapse
            // the text to zero width; the text ellipsizes instead of disappearing.
            Column(
                modifier = Modifier
                    .weight(2f)
                    .widthIn(min = 120.dp)
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.size(2.dp))
                Text(
                    text = mmSs(song.durationMs.toLong()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // Badges: offline availability and the now-playing marker
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isCurrent) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = "Playing",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (downloaded) {
                        OfflineBadge()
                    } else if (offline) {
                        OfflineBadge()
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            // The five row actions (~232 dp) are wider than a portrait card can show at
            // once, so the cluster scrolls horizontally instead of stealing the width the
            // title needs: every action stays reachable in portrait and in landscape.
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Play this queued track from its own position in the queue
                IconButton(onClick = { onPlay(song) }) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "Play",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onAddToPlaylist(song) }) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = "Add to playlist",
                        modifier = Modifier.size(18.dp)
                    )
                }
                // Remove from the queue
                IconButton(onClick = { onRemove(song) }) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Remove from queue",
                        modifier = Modifier.size(18.dp)
                    )
                }
                // Move up / move down follow the order the user sees
                IconButton(
                    onClick = onMoveUp,
                    enabled = canMoveUp
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = "Move up",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onMoveDown,
                    enabled = canMoveDown
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = "Move down",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineBadge() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Text(
            text = "Offline",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

/** Composable dialog to add [song] to an existing or newly created playlist. */
@Composable
private fun AddToPlaylistDialog(
    song: QueuedSong,
    playlistRepository: PlaylistRepository,
    onDismiss: () -> Unit
) {
    var newPlaylistName by remember { mutableStateOf("") }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    val playlists = remember { playlistRepository.load() }
    val playlistSong = remember(song) {
        PlaylistSong(
            id = song.id,
            title = song.title,
            artist = song.artist,
            durationMs = song.durationMs,
            localUri = song.localUri
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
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
                androidx.compose.material3.TextField(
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
            androidx.compose.material3.TextButton(onClick = {
                if (selectedPlaylistId != null) {
                    playlistRepository.addSong(selectedPlaylistId!!, playlistSong)
                    onDismiss()
                } else if (newPlaylistName.isNotBlank()) {
                    val newPly = playlistRepository.create(newPlaylistName)
                    playlistRepository.addSong(newPly.id, playlistSong)
                    onDismiss()
                }
            }) {
                Text("Add")
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Scans local audio via [LocalMusicSource] and merges new tracks into [repo].
 * Returns the merged queue and a human-readable result message.
 */
private fun scanLocalMusic(context: Context, repo: QueueRepository): Pair<List<QueuedSong>, String> {
    if (Build.VERSION.SDK_INT < 29) {
        return emptyList<QueuedSong>() to "Local music scanning requires Android 10 or newer"
    }
    val found = LocalMusicSource.queryLocalSongs(context.contentResolver)
    val loaded = repo.load()
    val existing = loaded?.second ?: emptyList()
    val existingIds = existing.map { it.id }.toHashSet()
    val newSongs = found.filter { it.id !in existingIds }
    val merged = existing + newSongs
    val state = loaded?.first ?: QueueState()
    repo.save(state, merged)
    return merged to if (newSongs.isEmpty()) {
        "Scanned local library — no new tracks found"
    } else {
        "Added ${newSongs.size} local tracks to the queue"
    }
}

