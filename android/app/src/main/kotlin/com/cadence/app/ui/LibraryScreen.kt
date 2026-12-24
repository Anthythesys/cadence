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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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
    preferredGenres: List<String> = emptyList(),
    preferredArtists: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    onOpenPlayer: () -> Unit = {},
    /** Opens the player as a read-only preview of [song] (keeps current playback). */
    onPreviewSong: (QueuedSong) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val downloadRepository: DownloadRepository = app.downloadRepository
    val playlistRepository: PlaylistRepository = app.playlistRepository

    // Queue data (songs + playhead) comes from the repository's observable queue: every
    // mutation goes through the repository's write funnel, so the "Now playing" row tracks
    // the player even while the tab stays composed. Null/empty until the first load below.
    val queueSnapshot by app.queueRepository.queueState.collectAsState()
    // A track id can appear twice in the persisted queue after an unusual
    // remove/restore sequence, and `enqueue` already dedupes by id — so the view
    // does the same (first occurrence wins). Keeping ids unique also keeps the
    // LazyColumn keys unique, which would otherwise crash the whole tab.
    val songs = queueSnapshot?.second?.distinctBy { it.id } ?: emptyList()
    // The playhead follows the CURRENT track's id rather than the raw index, so
    // deduping cannot make the "Now playing" row point at the wrong song.
    val currentSongId = queueSnapshot?.let { (state, list) ->
        list.getOrNull(state.index)?.id
    }
    val currentIndex = if (currentSongId != null) songs.indexOfFirst { it.id == currentSongId } else -1
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var addSongToPlaylist by remember { mutableStateOf<QueuedSong?>(null) }
    var scanTrigger by remember { mutableIntStateOf(0) }
    var scanAfterPermission by remember { mutableStateOf(false) }
    // Song removed by a row swipe together with the index it occupied, so "Undo" can
    // put it back exactly where it was.
    var undoTarget by remember { mutableStateOf<Pair<QueuedSong, Int>?>(null) }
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

    /**
     * Remove [song] from the player's timeline — the source of truth. The service's
     * persistTimeline() then writes the queue file, keeping the playhead and the
     * actually-playing song in sync. Falls back to a repo-only removal when the
     * player is not connected (nothing is playing to desync).
     */
    suspend fun removeFromPlayer(song: QueuedSong): Boolean {
        val ctrl = controller?.controller ?: return false
        return withContext(Dispatchers.Main) {
            val index = (0 until ctrl.mediaItemCount).firstOrNull { i ->
                ctrl.getMediaItemAt(i).mediaId == song.id
            } ?: return@withContext false
            runCatching { ctrl.removeMediaItem(index) }.isSuccess
        }
    }

    // A swiped-away row is undone from a snackbar: dismiss it automatically after 4s.
    LaunchedEffect(undoTarget) {
        if (undoTarget == null) return@LaunchedEffect
        delay(4000)
        undoTarget = null
    }

    /** Remove a row after a swipe, remembering its position for the Undo action. */
    fun requestRemoveWithUndo(song: QueuedSong) {
        val index = songs.indexOfFirst { it.id == song.id }
        scope.launch {
            val removedInPlayer = removeFromPlayer(song)
            if (!removedInPlayer) {
                withContext(Dispatchers.IO) {
                    runCatching { app.queueRepository.remove(song.id) }
                }
            }
            undoTarget = song to index
            refresh()
        }
    }

    /** Re-insert an undone song at its original position, in the player AND the repo. */
    fun undoRemove(song: QueuedSong, index: Int) {
        scope.launch {
            val ctrl = controller?.controller
            val item = mediaItemFor(song)
            var restoredInPlayer = false
            if (ctrl != null && item != null) {
                withContext(Dispatchers.Main) {
                    val insertAt = index.coerceIn(0, ctrl.mediaItemCount)
                    restoredInPlayer = runCatching { ctrl.addMediaItem(insertAt, item) }.isSuccess
                }
            }
            if (!restoredInPlayer) {
                // Player not connected: fall back to editing the repo directly.
                withContext(Dispatchers.IO) {
                    val loaded = runCatching { app.queueRepository.load() }.getOrNull()
                    if (loaded != null) {
                        val (state, current) = loaded
                        if (current.none { it.id == song.id }) {
                            val insertAt = index.coerceIn(0, current.size)
                            val restored = current.toMutableList().also { it.add(insertAt, song) }
                            val newIndex = if (index < state.index) state.index + 1 else state.index
                            app.queueRepository.save(
                                state.copy(index = newIndex.coerceIn(0, restored.lastIndex)),
                                restored
                            )
                        }
                    }
                }
            }
            undoTarget = null
            refresh()
        }
    }

    /**
     * Likes a swiped-right row. The gesture means "like", not "toggle", so an
     * already-liked song is left alone (the previous code told the user "Liked"
     * while actually UNLIKING it, because toggle() removes an existing entry).
     */
    fun likeSong(song: QueuedSong) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val already = runCatching { app.likedSongs.isLiked(song.id) }.getOrDefault(false)
                if (already) false
                else runCatching { app.likedSongs.toggle(song.id, song.title, song.artist, song.thumbnailUrl) }.getOrDefault(false)
            }
            scanMessage = if (result) "Liked \"${song.title}\"" else "Already liked \"${song.title}\""
        }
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

    fun togglePlayedSection() {
        playedExpanded = !playedExpanded
    }

    // ── Free drag-reorder state ─────────────────────────────────────────
    // The screen owns the list, so rows report their drag here instead of
    // moving one slot at a time. `dragOrder` is a local optimistic reorder
    // applied to the rendered list; nothing is persisted until the drop.
    val listState = rememberLazyListState()
    var dragQueueIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragOrder by remember { mutableStateOf<List<QueuedSong>?>(null) }
    // (from, to) index swaps made during the current drag; replayed on the player.
    var dragMoves by remember { mutableStateOf<List<Pair<Int, Int>>>(emptyList()) }

    // During a drag the rows render the optimistic order; otherwise the persisted
    // (deduped) queue. Keys are POSITION-only, so they stay stable while the list
    // reorders and can never collide (ids may repeat in the underlying data).
    val displaySongs = dragOrder ?: songs
    val displayIndex = currentSongId?.let { id -> displaySongs.indexOfFirst { it.id == id } } ?: -1
    val inRange = displayIndex in 0 until displaySongs.size
    val nowPlaying = if (inRange) listOf(displaySongs[displayIndex]) else emptyList()
    val nextUp = if (inRange) displaySongs.drop(displayIndex + 1) else displaySongs
    val played = if (inRange) displaySongs.take(displayIndex) else emptyList()

    /** LazyColumn key → absolute queue index, rebuilt with the sections. */
    val rowQueueIndex = remember(displaySongs, displayIndex) {
        buildMap {
            if (displayIndex in 0 until displaySongs.size) put("now_$displayIndex", displayIndex)
            nextUp.forEachIndexed { i, _ -> put("next_${displayIndex + 1 + i}", displayIndex + 1 + i) }
            played.forEachIndexed { i, _ -> put("played_$i", i) }
        }
    }

    /** Absolute queue index → LazyColumn key (the reverse lookup the drag needs). */
    val keyForQueueIndex = remember(displaySongs, displayIndex) {
        buildMap {
            if (displayIndex in 0 until displaySongs.size) put(displayIndex, "now_$displayIndex")
            nextUp.forEachIndexed { i, _ -> put(displayIndex + 1 + i, "next_${displayIndex + 1 + i}") }
            played.forEachIndexed { i, _ -> put(i, "played_$i") }
        }
    }

    /** Toggle the playable-position up/down enabled state for a row. */
    fun canMoveUp(song: QueuedSong): Boolean =
        displaySongs.indexOfFirst { it.id == song.id } > 0

    fun canMoveDown(song: QueuedSong): Boolean {
        val idx = displaySongs.indexOfFirst { it.id == song.id }
        return idx >= 0 && idx < displaySongs.lastIndex
    }

    val startDrag: (Int) -> Unit = { start ->
        dragQueueIndex = start
        dragOffsetY = 0f
        dragOrder = displaySongs
        // Every swap performed during the drag is recorded and replayed on the
        // player with moveMediaItem(), which reorders without rebuilding the
        // timeline (setMediaItems would reset playback and audibly stop it).
        dragMoves = emptyList()
    }

    /**
     * Reports vertical drag travel. The song moves one slot per row of travel in
     * the direction of the drag, and the leftover travel lifts it over its
     * neighbour - so the row follows the finger freely and drops where released.
     * Dragging past the viewport edge scrolls the list.
     */
    val moveDrag: (Float) -> Unit = moveDrag@{ delta ->
        var from = dragQueueIndex ?: return@moveDrag
        if (from !in displaySongs.indices) return@moveDrag
        dragOffsetY += delta

        val info = listState.layoutInfo
        val dragged = info.visibleItemsInfo.firstOrNull { item ->
            item.key == keyForQueueIndex[from]
        } ?: return@moveDrag

        // Row pitch = the distance between two adjacent visible rows, which already
        // includes the list's 8.dp spacing (no Density lookup needed).
        val step = (info.visibleItemsInfo.getOrNull(1)?.offset ?: (dragged.offset + dragged.size))
            .minus(info.visibleItemsInfo.getOrNull(0)?.offset ?: dragged.offset).toFloat()
        if (step <= 0f) return@moveDrag
        val direction = kotlin.math.sign(dragOffsetY).toInt()
        if (direction == 0) return@moveDrag

        // Consume the travel in whole rows, so one large MOVE event (or a fast
        // flick) still advances the song several slots instead of just one.
        while (kotlin.math.abs(dragOffsetY) >= step) {
            val to = from + direction
            if (to !in displaySongs.indices) break
            val reordered = displaySongs.toMutableList()
            val moved = reordered.removeAt(from)
            val movedAgain = moved
            reordered.add(to, movedAgain)
            dragOrder = reordered
            dragMoves = dragMoves + (from to to)
            dragQueueIndex = to
            from = to
            dragOffsetY -= direction * step
        }
    }

/**
     * Applies the drag's recorded swaps to the player without rebuilding the
     * timeline, so playback never stops. `moveMediaItem` reorders in place;
     * `setMediaItems` would reset the player and audibly interrupt the song.
     */
    val endDrag: () -> Unit = endDrag@{
        val order = dragOrder ?: return@endDrag
        val moves = dragMoves
        val playedId = currentSongId ?: order.getOrNull(displayIndex)?.id
        val newIndex = order.indexOfFirst { it.id == playedId }.coerceAtLeast(0)
        dragQueueIndex = null
        dragOffsetY = 0f
        dragOrder = null
        dragMoves = emptyList()
        if (moves.isEmpty()) return@endDrag

        scope.launch {
            val ctrl = controller?.controller
            if (ctrl != null && moves.isNotEmpty()) {
                // MediaController calls must run on the main thread.
                withContext(Dispatchers.Main) {
                    runCatching { moves.forEach { (from, to) -> ctrl.moveMediaItem(from, to) } }
                }
            }
            withContext(Dispatchers.IO) {
                runCatching {
                    app.queueRepository.save(
                        QueueState(index = newIndex.coerceIn(0, order.lastIndex), positionMs = 0L),
                        order
                    )
                }
            }
        }
    }
    // The list fills the tab; the Undo snackbar is overlaid at the bottom.
    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "queue_header") {
                Column {
                    Text(
                        text = "Queued tracks (${displaySongs.size})",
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
                            accent = true
                        )
                    }
                    // The id alone is not a safe key (a persisted queue can hold the
                    // same id twice), so the absolute position is part of the key.
                    item(key = "now_$displayIndex") {
                        QueuedSongCard(
                            song = nowPlaying[0],
                            thumbnailUrls = thumbnailUrls,
                            isCurrent = true,
                            dimmed = false,
                            canMoveUp = canMoveUp(nowPlaying[0]),
                            canMoveDown = canMoveDown(nowPlaying[0]),
                            queueIndex = displayIndex,
                            onAddToPlaylist = { row -> requestAddToPlaylist(row) },
                            onPlay = { row -> playQueued(row) },
                            // Cover tap is reserved for the full player (owned by MainActivity).
                            onOpenPlayer = onOpenPlayer,
                            onPreviewSong = onPreviewSong,
                            onLike = { row -> likeSong(row) },
                            onRemove = { row -> requestRemoveWithUndo(row) },
                            isDragging = dragQueueIndex == displayIndex,
                            dragOffsetY = if (dragQueueIndex == displayIndex) dragOffsetY else 0f,
                            onDragStart = startDrag,
                            onDragMove = moveDrag,
                            onDragEnd = endDrag
                        )
                    }
                }

                // ── Next up (queue order preserved) ───────────────────────────
                if (nextUp.isNotEmpty()) {
                    item(key = "section_next_up") {
                        SectionHeader(title = "Next up", subtitle = "${nextUp.size} tracks")
                    }
                    itemsIndexed(nextUp, key = { i, _ -> "next_${displayIndex + 1 + i}" }) { i, song ->
                        val queueIndex = displayIndex + 1 + i
                        QueuedSongCard(
                            song = song,
                            thumbnailUrls = thumbnailUrls,
                            isCurrent = false,
                            dimmed = false,
                            canMoveUp = canMoveUp(song),
                            canMoveDown = canMoveDown(song),
                            queueIndex = queueIndex,
                            onAddToPlaylist = { row -> requestAddToPlaylist(row) },
                            onPlay = { row -> playQueued(row) },
                            // Cover tap is reserved for the full player (owned by MainActivity).
                            onOpenPlayer = onOpenPlayer,
                            onPreviewSong = onPreviewSong,
                            onLike = { row -> likeSong(row) },
                            onRemove = { row -> requestRemoveWithUndo(row) },
                            isDragging = dragQueueIndex == queueIndex,
                            dragOffsetY = if (dragQueueIndex == queueIndex) dragOffsetY else 0f,
                            onDragStart = startDrag,
                            onDragMove = moveDrag,
                            onDragEnd = endDrag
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
                        itemsIndexed(played, key = { i, _ -> "played_$i" }) { _, song ->
                            val queueIndex = played.indexOfFirst { it.id == song.id }
                            QueuedSongCard(
                                song = song,
                                thumbnailUrls = thumbnailUrls,
                                isCurrent = false,
                                dimmed = true,
                                canMoveUp = canMoveUp(song),
                                canMoveDown = canMoveDown(song),
                                queueIndex = queueIndex,
                                onAddToPlaylist = { row -> requestAddToPlaylist(row) },
                                onPlay = { row -> playQueued(row) },
                                // Cover tap is reserved for the full player (owned by MainActivity).
                                onOpenPlayer = onOpenPlayer,
                                onPreviewSong = onPreviewSong,
                                onLike = { row -> likeSong(row) },
                                onRemove = { row -> requestRemoveWithUndo(row) },
                                isDragging = dragQueueIndex == queueIndex,
                                dragOffsetY = if (dragQueueIndex == queueIndex) dragOffsetY else 0f,
                                onDragStart = startDrag,
                                onDragMove = moveDrag,
                                onDragEnd = endDrag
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

        undoTarget?.let { (song, index) ->
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
                action = {
                    TextButton(onClick = { undoRemove(song, index) }) {
                        Text("Undo")
                    }
                }
            ) {
                Text("Removed \"${song.title}\"")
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
        localFile = localFile,
        playlistName = song.playlistName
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
 * Queued song card with an "Offline" badge and the now-playing highlight. Tap the title
 * to play, the cover to open the player, and long-press-drag the row to reorder. Swipe
 * left to remove (with Undo) or right to like; add-to-playlist stays inline.
 */
@Composable
private fun QueuedSongCard(
    song: QueuedSong,
    thumbnailUrls: Map<String, String> = emptyMap(),
    isCurrent: Boolean,
    dimmed: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    /** Absolute index in the queue, used to drive free drag-reordering. */
    queueIndex: Int,
    onAddToPlaylist: (QueuedSong) -> Unit,
    onPlay: (QueuedSong) -> Unit = {},
    onOpenPlayer: () -> Unit = {},
    onPreviewSong: (QueuedSong) -> Unit = {},
    onRemove: (QueuedSong) -> Unit = {},
    onLike: (QueuedSong) -> Unit = {},
    /** True while this row is the one being dragged (lift + shadow + z-order). */
    isDragging: Boolean = false,
    /** Vertical follow offset of the dragged row, in pixels. */
    dragOffsetY: Float = 0f,
    onDragStart: (Int) -> Unit = {},
    onDragMove: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {}
) {
    // Offline = a local file is on disk, so the row plays without internet.
    // NOTE: `needsResolution` is the opposite flag (no local file, the player must
    // resolve it), so it must never gate this badge.
    val offline = !song.localUri.isNullOrBlank()
    val containerColor = when {
        isCurrent -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    // Kept outside pointerInput so graphicsLayer can follow the horizontal swipe.
    var swipeOffset by remember { mutableFloatStateOf(0f) }

    // The drag detector lives inside `pointerInput(Unit)`, which never restarts:
    // without these the block would keep invoking the FIRST composition's
    // lambdas (and its first `queueIndex`), so a reorder mid-drag would act on
    // stale data and the wrong row would start moving.
    val currentIndex by rememberUpdatedState(queueIndex)
    val dragStart by rememberUpdatedState(onDragStart)
    val dragMove by rememberUpdatedState(onDragMove)
    val dragEnd by rememberUpdatedState(onDragEnd)
    val like by rememberUpdatedState(onLike)
    val remove by rememberUpdatedState(onRemove)
    // Position-based LazyColumn keys reuse this composable for a DIFFERENT song
    // after a removal, but pointerInput(Unit) never restarts — so it must read
    // the current song, not the one captured on first composition.
    val currentSong by rememberUpdatedState(song)

    // The card slides horizontally; the space it vacates is filled by a layer that
    // reveals which action the swipe will trigger (like on the left, delete on
    // the right), fading/scaling in as the gesture approaches the threshold.
    val swipeThresholdPx = with(LocalDensity.current) { 64.dp.toPx() }
    val swipeProgress = (kotlin.math.abs(swipeOffset) / swipeThresholdPx).coerceIn(0f, 1f)
    Box(modifier = Modifier.fillMaxWidth()) {
        // Revealed background (same footprint as the card).
        if (swipeOffset != 0f) {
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
                            modifier = Modifier
                                .size((20 + 10 * swipeProgress).dp)
                                .alpha(swipeProgress)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (swipeOffset < 0f) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Remove",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .size((20 + 10 * swipeProgress).dp)
                                .alpha(swipeProgress)
                        )
                    }
                }
            }
        }

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (dimmed) 0.6f else 1f)
                // Lifted above its neighbours while dragged so it visibly "comes off
                // the list" and is never clipped by the neighbouring rows.
                .zIndex(if (isDragging) 1f else 0f)
                .graphicsLayer {
                    translationY = dragOffsetY
                    translationX = swipeOffset
                    // A tiny scale-up plus a shadow reads as "picked up".
                    val s = if (isDragging) 1.04f else 1f
                    scaleX = s
                    scaleY = s
                    shadowElevation = if (isDragging) 16.dp.toPx() else 0f
                },
            elevation = CardDefaults.elevatedCardElevation(
                defaultElevation = if (isDragging) 8.dp else 1.dp
            ),
            colors = CardDefaults.elevatedCardColors(containerColor = containerColor)
        ) {
            // Outer wrapper handles horizontal swipes. It must be the PARENT detector:
            // detectDragGesturesAfterLongPress consumes pointer events in the Initial
            // pass, which would starve a nested swipe detector. The horizontal detector
            // only consumes once horizontal slop is passed, so vertical long-press
            // drags still reach the inner reorder detector.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        val threshold = 64.dp.toPx()
                        detectHorizontalDragGestures(
                            onDragStart = { swipeOffset = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                swipeOffset = (swipeOffset + dragAmount).coerceIn(
                                    -threshold * 2f,
                                    threshold * 2f
                                )
                            },
                            onDragEnd = {
                                when {
                                    swipeOffset < -threshold -> remove(currentSong)
                                    swipeOffset > threshold -> like(currentSong)
                                }
                                swipeOffset = 0f
                            },
                            onDragCancel = { swipeOffset = 0f }
                        )
                    }
            ) {
                // Inner wrapper: long-press drag reorders. The step amount is reported
                // to the screen (which owns the list), so the row follows the finger
                // freely and drops wherever it is released.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragStart(currentIndex) },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragMove(dragAmount.y)
                                },
                                onDragEnd = { dragEnd() },
                                onDragCancel = { dragEnd() }
                            )
                        }
                ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { onPreviewSong(song) },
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
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onPlay(song) }
                    )
                    Text(
                        text = song.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!song.playlistName.isNullOrBlank()) {
                        Text(
                            text = "from ${song.playlistName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.size(2.dp))
                    Text(
                        text = mmSs(song.durationMs.toLong()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // Offline availability badge only; the current row is highlighted by its color.
                    if (offline) {
                        OfflineBadge()
                    }
                }
                Spacer(Modifier.size(12.dp))
                // The only remaining inline action; reordering is a long-press drag.
                IconButton(onClick = { onAddToPlaylist(song) }) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = "Add to playlist",
                        modifier = Modifier.size(18.dp)
                    )
                }
                }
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

