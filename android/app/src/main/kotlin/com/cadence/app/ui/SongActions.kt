package com.cadence.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.cadence.app.CadenceApp
import com.cadence.app.data.Playlist
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.ResilientStreamResolver
import com.cadence.app.recommend.ListeningHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Map a listening-history entry to a [PlaylistSong] for download / playlist actions. */
internal fun playlistSongFromEntry(entry: ListeningHistory.Entry): PlaylistSong = PlaylistSong(
    id = entry.trackId,
    title = entry.title.orEmpty().ifBlank { "Untitled Track" },
    artist = entry.artist.orEmpty().ifBlank { "Unknown Artist" },
    thumbnailUrl = entry.thumbnailUrl,
    source = if (entry.trackId.startsWith("spotify:", ignoreCase = true)) "spotify" else "youtube"
)

/** Look up a user playlist by its display name (case-insensitive), off the main thread. */
internal suspend fun findPlaylistByName(app: CadenceApp, name: String?): Playlist? =
    withContext(Dispatchers.IO) {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) null
        else app.playlistRepository.load().firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
    }

/**
 * Resolve and download every online, not-yet-downloaded song in [songs].
 * Returns a user-facing status message; never throws to the caller.
 */
internal suspend fun downloadOnlineSongs(
    app: CadenceApp,
    songs: List<PlaylistSong>
): String = withContext(Dispatchers.IO) {
    val todo = songs.filter {
        it.id.isNotBlank() && it.localUri == null && !app.downloadRepository.isDownloaded(it.id)
    }
    if (todo.isEmpty()) return@withContext "All songs are already downloaded"
    var done = 0
    var failed = 0
    for (raw in todo) {
        // Spotify ids must first be mapped to a YouTube video id, matching playback.
        val song = if (raw.source == "spotify") {
            val videoId = runCatching {
                app.spotifyResolver.resolveVideoId(raw.title, raw.artist)
            }.getOrNull()
            videoId?.let { raw.copy(id = it, source = "youtube") }
        } else raw
        if (song == null) {
            failed++
            continue
        }
        val result = runCatching { app.resolver.resolve(song.id) }.getOrNull()
        if (result is ResilientStreamResolver.ResolverResult.Success) {
            val downloaded = app.downloadRepository.download(song, result.url, result.headers)
            if (downloaded != null) done++ else failed++
        } else {
            failed++
        }
    }
    when {
        done == 0 -> "Download failed (${failed} ${if (failed == 1) "song" else "songs"})"
        failed > 0 -> "Downloaded $done of ${todo.size} songs ($failed failed)"
        else -> "Downloaded $done ${if (done == 1) "song" else "songs"}"
    }
}

/**
 * Long-press song actions shared by home song rows: the player's ⋮ options minus
 * sleep timer and audio output ("Queue"), plus Download song, Download playlist
 * (enabled only when playback has a named playlist), and Add to playlist.
 */
@Composable
internal fun SongActionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    song: PlaylistSong,
    app: CadenceApp,
    controller: PlaybackController?,
    onOpenQueue: () -> Unit,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showAddToPlaylist by remember { mutableStateOf(false) }
    val currentPlaylist = controller?.currentPlaylist
    val hasPlaylist = !currentPlaylist.isNullOrBlank()

    if (showAddToPlaylist) {
        AddSongToPlaylistDialog(
            song = song,
            playlistRepository = app.playlistRepository,
            onAdded = { onNotice("Added to playlist") },
            onDismiss = { showAddToPlaylist = false }
        )
    }

    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text("Queue") },
            leadingIcon = { Icon(Icons.Default.List, contentDescription = null) },
            onClick = {
                onDismiss()
                onOpenQueue()
            }
        )
        DropdownMenuItem(
            text = { Text("Download song") },
            leadingIcon = { Icon(Icons.Default.ShoppingCart, contentDescription = null) },
            onClick = {
                onDismiss()
                scope.launch { onNotice(downloadOnlineSongs(app, listOf(song))) }
            }
        )
        DropdownMenuItem(
            text = { Text("Download playlist") },
            leadingIcon = { Icon(Icons.Default.ShoppingCart, contentDescription = null) },
            enabled = hasPlaylist,
            onClick = {
                onDismiss()
                val name = currentPlaylist ?: return@DropdownMenuItem
                scope.launch {
                    val playlist = findPlaylistByName(app, name)
                    onNotice(
                        if (playlist == null) {
                            "Playing playlist \"$name\" was not found in your playlists"
                        } else {
                            downloadOnlineSongs(app, playlist.songs)
                        }
                    )
                }
            }
        )
        DropdownMenuItem(
            text = { Text("Add to playlist") },
            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
            onClick = {
                onDismiss()
                showAddToPlaylist = true
            }
        )
    }
}
