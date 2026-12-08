package com.cadence.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cadence.app.CadenceApp
import com.cadence.app.data.DownloadRepository
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.QueuedSong
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueueRepository
import com.cadence.app.playback.QueueState
import com.cadence.app.source.LocalMusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var songs by remember { mutableStateOf<List<QueuedSong>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var addSongToPlaylist by remember { mutableStateOf<QueuedSong?>(null) }
    var scanTrigger by remember { mutableIntStateOf(0) }
    var scanAfterPermission by remember { mutableStateOf(false) }
    var clearTrigger by remember { mutableIntStateOf(0) }
    var removeTrigger by remember { mutableStateOf<QueuedSong?>(null) }
    val downloadRepository: DownloadRepository = app.downloadRepository
    val playlistRepository: PlaylistRepository = app.playlistRepository

    // Precompute downloaded IDs off the main thread to avoid per-row File.exists() in composition
    val downloadedIds by produceState<Set<String>>(emptySet()) {
        value = withContext(Dispatchers.IO) {
            downloadRepository.load().map { it.id }.toSet()
        }
    }

    LaunchedEffect(Unit) {
        songs = withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.load()?.second ?: emptyList() }
                .getOrDefault(emptyList())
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
        if (outcome.isSuccess) {
            val (merged, message) = outcome.getOrThrow()
            songs = merged
            scanMessage = message
        } else {
            scanMessage = "Scan failed: ${outcome.exceptionOrNull()?.message ?: "unknown error"}"
        }
    }

    LaunchedEffect(clearTrigger) {
        if (clearTrigger == 0) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.clear() }
        }
        songs = emptyList()
        scanMessage = "Queue cleared."
    }

    // Remove one queued track (from the card's remove action)
    LaunchedEffect(removeTrigger) {
        val target = removeTrigger ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                app.queueRepository.load()
            }.getOrNull()?.let { (state, list) ->
                app.queueRepository.save(state, list.filterNot { it.id == target.id })
            }
        }
        songs = songs.filterNot { it.id == target.id }
        removeTrigger = null
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Queue",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${songs.size} ${if (songs.size == 1) "track" else "tracks"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        val needsRuntimePermission = Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) !=
            PackageManager.PERMISSION_GRANTED

        item {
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
            item {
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

        item {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text(
                text = "Queued tracks",
                style = MaterialTheme.typography.titleMedium
            )
        }

        if (songs.isEmpty()) {
            item {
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
            items(songs, key = { it.id }) { song ->
                QueuedSongCard(
                    song = song,
                    downloadedIds = downloadedIds,
                    playlistRepository = playlistRepository,
                    controller = controller,
                    onAddToPlaylist = { addSongToPlaylist = it },
                    onPlay = { queued -> playQueuedSong(queued, controller) },
                    onRemove = { queued -> removeTrigger = queued }
                )
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                TextButton(
                    onClick = {
                        confirmClear = true
                    },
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
                TextButton(
                    onClick = {
                        confirmClear = false
                        clearTrigger++
                    }
                ) {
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

/** Play a queued song through the shared player (local file if present, else `app://`). */
private fun playQueuedSong(
    song: QueuedSong,
    controller: PlaybackController?
) {
    val mediaController = controller?.controller ?: return
    val uri = if (!song.localUri.isNullOrBlank()) {
        android.net.Uri.fromFile(java.io.File(song.localUri!!))
    } else {
        android.net.Uri.parse("app://${song.id}")
    }
    val item = MediaItem.Builder()
        .setUri(uri)
        .setMediaId(song.id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artist)
                .build()
        )
        .build()
    mediaController.setMediaItems(listOf(item))
    mediaController.prepare()
    mediaController.play()
}

/** Queued song card with offline badge from downloadedIds set and Add to playlist action. */
@Composable
private fun QueuedSongCard(
    song: QueuedSong,
    downloadedIds: Set<String>,
    playlistRepository: PlaylistRepository,
    controller: PlaybackController?,
    onAddToPlaylist: (QueuedSong) -> Unit,
    onPlay: (QueuedSong) -> Unit = {},
    onRemove: (QueuedSong) -> Unit = {}
) {
    val offline = song.needsResolution
    val downloaded = song.id in downloadedIds
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatDuration(song.durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // Show badges
                if (downloaded) {
                    Spacer(Modifier.height(2.dp))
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
                } else if (offline) {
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
            }
            Spacer(Modifier.size(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Play this queued track (was a dead no-op button).
                IconButton(onClick = { onPlay(song) }) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { onAddToPlaylist(song) }) {
                    Icon(Icons.Default.Add, contentDescription = "Add to playlist", modifier = Modifier.size(18.dp))
                }
                // Remove from the queue (was a dead no-op button).
                IconButton(onClick = { onRemove(song) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove from queue", modifier = Modifier.size(18.dp))
                }
            }
        }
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
    val state = loaded?.first ?: QueueState(items = merged)
    repo.save(state, merged)
    return merged to if (newSongs.isEmpty()) {
        "Scanned local library — no new tracks found"
    } else {
        "Added ${newSongs.size} local tracks to the queue"
    }
}

/** Extension to format duration from milliseconds. */
private fun Int.formatDuration(): String {
    val totalSeconds = this / 1000
    return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60)
}
