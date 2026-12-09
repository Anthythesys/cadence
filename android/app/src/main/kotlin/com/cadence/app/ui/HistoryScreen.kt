@file:Suppress("MemberVisibilityCanBePrivate")

package com.cadence.app.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.cadence.app.CadenceApp
import com.cadence.app.data.Artwork
import com.cadence.app.recommend.ListeningHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * History screen: show recent listening history.
 * Displays the most recent [ListeningHistory] entries, newest first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    app: CadenceApp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val history: ListeningHistory = app.history
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<ListeningHistory.Entry>>(emptyList()) }
    /** id -> cover art, snapshotted off the main thread on load (never read per row). */
    var thumbnails by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var clearError by remember { mutableStateOf<String?>(null) }

    // Load recent entries on first composition
    LaunchedEffect(Unit) {
        loading = true
        entries = withContext(Dispatchers.IO) {
            history.recentEntries(30)
        }
        // Gap-fill missing covers: songs that entered through Speed Dial/Recommended/mixes
        // were never seen by Search, so their artwork lives in the persisted cache.
        thumbnails = withContext(Dispatchers.IO) {
            runCatching { app.thumbnailCache.entries() }.getOrDefault(emptyMap())
        }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Listening History") },
                actions = {
                    IconButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                history.clear()
                            }
                            entries = emptyList()
                        }
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "Clear history")
                    }
                }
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
                    Text("Loading history…")
                } else if (entries.isEmpty()) {
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Default.List, contentDescription = null, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("No listening history yet")
                        Spacer(Modifier.height(4.dp))
                        Text("Play some tracks and check back later")
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(items = entries, key = { "h_${it.trackId}_${it.timestamp}" }) { entry ->
                            HistoryCard(entry = entry, thumbnails = thumbnails)
                        }
                    }
                }

                clearError?.let { message ->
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

/** One history entry. Online tracks keep their raw string id (e.g. YouTube id);
 * local files keep their file-based id.
 */
@Composable
private fun HistoryCard(entry: ListeningHistory.Entry, thumbnails: Map<String, String> = emptyMap()) {
    val dateFormatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
    val timestamp = dateFormatter.format(java.util.Date(entry.timestamp))
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(16.dp)) {
            Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                val artworkUrl = Artwork.resolve(entry.trackId, entry.thumbnailUrl) { id -> thumbnails[id] }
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title ?: entry.trackId,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                val artist = entry.artist
                if (!artist.isNullOrBlank()) {
                    Text(
                        text = artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Recorded $timestamp",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.size(12.dp))
            Text(
                text = "Played",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
