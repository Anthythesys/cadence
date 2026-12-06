package com.cadence.app.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cadence.app.CadenceApp
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueuedSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val FIRST_LAUNCH_SEED = intArrayOf(0, 1, 2, 3, 4, 5, 6)

private const val RECOMMENDATION_COUNT = 6

internal fun formatDuration(ms: Int): String {
    val totalSeconds = ms / 1000
    return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60)
}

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

    LaunchedEffect(refreshSignal) {
        loading = true
        inferenceError = null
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
    }

    LaunchedEffect(Unit) {
        queuedSongs = withContext(Dispatchers.IO) {
            runCatching { app.queueRepository.load()?.second ?: emptyList() }
                .getOrDefault(emptyList())
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HeroCard(modelStatus = modelStatus)
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recommended for you",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = onRefresh, enabled = !loading) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text("Refresh")
                }
            }
        }

        if (loading) {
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
                        text = "Generating recommendations…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            inferenceError?.let { message ->
                item {
                    RecommendationErrorCard(message)
                }
            }
            suggestions?.let { ids ->
                if (ids.isEmpty()) {
                    item {
                        Text(
                            text = "No more recommendations right now — play a few tracks and try again.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                ids.forEachIndexed { index, trackId ->
                    item {
                        RecommendationCard(rank = index + 1, trackId = trackId)
                    }
                }
            }
        }

        item {
            NowPlayingCard(songs = queuedSongs, controller = controller)
        }
    }
}

@Composable
private fun HeroCard(modelStatus: Int) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Cadence",
                style = MaterialTheme.typography.headlineMedium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Smarter, calmer listening",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            SuggestionChip(
                onClick = {},
                label = {
                    Text(
                        when (modelStatus) {
                            1 -> "Model ready"
                            -1 -> "Model unavailable"
                            else -> "Checking model…"
                        }
                    )
                }
            )
        }
    }
}

@Composable
private fun RecommendationCard(rank: Int, trackId: Int) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Track #$trackId",
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Rank #$rank",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.size(12.dp))
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "#$rank",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun RecommendationErrorCard(message: String) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Recommendation failed",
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

@Composable
private fun NowPlayingCard(songs: List<QueuedSong>, controller: PlaybackController) {
    val connected = controller.connected
    val isPlaying = controller.isPlaying
    val fallback = songs.firstOrNull()
    val title = controller.currentTitle ?: fallback?.title
    val artist = controller.currentArtist ?: fallback?.artist

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Now playing",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            if (title == null) {
                Text(
                    text = "Nothing queued — add tracks from your library",
                    style = MaterialTheme.typography.bodyMedium
                )
            } else {
                val durationText = fallback?.let { " · ${formatDuration(it.durationMs)}" }
                val subtitle = artist?.let { "$it$durationText" } ?: durationText
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.size(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { controller.play() },
                    enabled = connected && !isPlaying
                ) {
                    Text("Play")
                }
                OutlinedButton(
                    onClick = { controller.pause() },
                    enabled = connected && isPlaying
                ) {
                    Text("Pause")
                }
                OutlinedButton(
                    onClick = { controller.next() },
                    enabled = connected
                ) {
                    Text("Next")
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (connected) "Ready" else "Connecting to player…",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
