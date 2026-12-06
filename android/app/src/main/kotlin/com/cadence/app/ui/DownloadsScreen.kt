@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.content.Context
import android.net.Uri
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import coil.compose.AsyncImage
import com.cadence.app.CadenceApp
import com.cadence.app.data.DownloadRepository
import com.cadence.app.data.DownloadedSong
import com.cadence.app.playback.PlaybackController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Downloads screen: lists downloaded songs with thumbnail, title, artist,
 * size, and Delete button. Shows empty state when no downloads.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val downloadRepository: DownloadRepository = app.downloadRepository

    var downloads by remember { mutableStateOf<List<DownloadedSong>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Load downloads on first composition
    LaunchedEffect(Unit) {
        loading = true
        downloads = withContext(Dispatchers.IO) {
            downloadRepository.load()
        }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloads") }
            )
        },
        content = { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 16.dp)
            ) {
                if (loading) {
                    Text("Loading downloads…")
                } else if (downloads.isEmpty()) {
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("No downloaded tracks")
                        Spacer(Modifier.height(4.dp))
                        Text("Download songs from search or playlists to listen offline")
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        downloads.forEach { song ->
                            item {
                                DownloadedSongCard(
                                    song = song,
                                    onPlay = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                val path = downloadRepository.localPath(song.id)
                                                if (path != null && controller?.connected == true) {
                                                    val metadataBuilder = MediaMetadata.Builder()
                                                        .setTitle(song.title)
                                                        .setArtist(song.artist)
                                                    song.thumbnailUrl?.let { url ->
                                                        metadataBuilder.setArtworkUri(Uri.parse(url))
                                                    }
                                                    val item = MediaItem.Builder()
                                                        .setUri(android.net.Uri.fromFile(java.io.File(path)))
                                                        .setMediaId(song.id)
                                                        .setMediaMetadata(metadataBuilder.build())
                                                        .build()
                                                    controller.controller?.setMediaItems(listOf(item))
                                                    controller.controller?.prepare()
                                                    controller.controller?.play()
                                                }
                                            }
                                        }
                                    },
                                    onDelete = {
                                        scope.launch {
                                            val deleted = withContext(Dispatchers.IO) {
                                                downloadRepository.delete(song.id)
                                            }
                                            if (deleted) {
                                                downloads = downloads.filterNot { it.id == song.id }
                                            } else {
                                                deleteError = "Failed to delete ${song.title}"
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                deleteError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
        }
    )
}

/** One downloaded song card. */
@Composable
private fun DownloadedSongCard(
    song: DownloadedSong,
    onPlay: () -> Unit,
    onDelete: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(16.dp)) {
            AsyncImage(
                model = song.thumbnailUrl,
                contentDescription = "Album art",
                modifier = Modifier.size(48.dp),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text("${song.bytes / 1024 / 1024} MB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.size(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = onPlay) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete")
                }
            }
        }
    }
}

/** Extension to format file size. */
private fun Long.toMB(): Long {
    return this / 1024 / 1024
}
