@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import com.cadence.app.ui.CadenceIcons
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import coil.compose.AsyncImage
import com.cadence.app.CadenceApp
import com.cadence.app.playback.PlaybackController
import com.cadence.app.data.LyricsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen player screen shown when showPlayer is true.
 * Uses the shared PlaybackController from MainActivity.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    onClose: () -> Unit
) {
    BackHandler { onClose() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentTitle = controller?.currentTitle
    val currentArtist = controller?.currentArtist
    val currentArtworkUri = controller?.currentArtworkUri
    val isPlaying = controller?.isPlaying
    val connected = controller?.connected

    var sleepTimerMinutes by remember { mutableIntStateOf(0) }
    var lyricsText by remember { mutableStateOf<String?>(null) }
    var lyricsLoading by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }

    // Load lyrics when the song changes or lyrics toggle is enabled
    LaunchedEffect(currentTitle, currentArtist, showLyrics) {
        val title = currentTitle
        val artist = currentArtist
        if (showLyrics && title != null && artist != null) {
            lyricsLoading = true
            scope.launch(Dispatchers.IO) {
                lyricsText = app.lyricsRepository.lyrics(title = title, artist = artist)
                lyricsLoading = false
            }
        } else {
            lyricsText = null
        }
    }

    // Sleep timer chips
    LaunchedEffect(sleepTimerMinutes) {
        if (sleepTimerMinutes > 0) {
            controller?.setSleepTimer(sleepTimerMinutes)
            // Reset after setting
            sleepTimerMinutes = 0
        }
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val scrollState = rememberScrollState()

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        if (isLandscape) {
            // LANDSCAPE: Row with album art on left, scrollable content on right
            Row(modifier = Modifier.fillMaxSize()) {
                // Album art - takes ~40% width, constrained by height
                Box(
                    modifier = Modifier
                        .weight(0.4f)
                        .aspectRatio(1f)
                        .heightIn(max = 320.dp)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = CircleShape
                    ) {
                        if (currentArtworkUri != null) {
                            AsyncImage(
                                model = currentArtworkUri,
                                contentDescription = "Album art",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Album art",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.requiredSize(96.dp)
                            )
                        }
                    }
                }

                // Scrollable content column
                Column(
                    modifier = Modifier
                        .weight(0.6f)
                        .fillMaxHeight()
                        .verticalScroll(scrollState)
                        .padding(PaddingValues(16.dp, 24.dp, 16.dp, 24.dp)),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PlayerContent(
                        currentTitle = currentTitle,
                        currentArtist = currentArtist,
                        isPlaying = isPlaying,
                        controller = controller,
                        sleepTimerMinutes = sleepTimerMinutes,
                        onSleepTimerChange = { sleepTimerMinutes = it },
                        showLyrics = showLyrics,
                        lyricsLoading = lyricsLoading,
                        lyricsText = lyricsText,
                        onToggleLyrics = { showLyrics = !showLyrics },
                        titleMaxLines = 2
                    )
                }
            }
        } else {
            // PORTRAIT: Single scrollable column
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(PaddingValues(16.dp, 24.dp, 16.dp, 24.dp)),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Album art - content-sized with aspect ratio
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .heightIn(max = 320.dp),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = CircleShape
                    ) {
                        if (currentArtworkUri != null) {
                            AsyncImage(
                                model = currentArtworkUri,
                                contentDescription = "Album art",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Album art",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.requiredSize(96.dp)
                            )
                        }
                    }
                }

                PlayerContent(
                    currentTitle = currentTitle,
                    currentArtist = currentArtist,
                    isPlaying = isPlaying,
                    controller = controller,
                    sleepTimerMinutes = sleepTimerMinutes,
                    onSleepTimerChange = { sleepTimerMinutes = it },
                    showLyrics = showLyrics,
                    lyricsLoading = lyricsLoading,
                    lyricsText = lyricsText,
                    onToggleLyrics = { showLyrics = !showLyrics },
                    titleMaxLines = 1
                )
            }
        }

        // Close button overlay at top right (always visible, not in scroll)
        IconButton(
            onClick = { onClose() },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
        ) {
            Icon(Icons.Default.Close, contentDescription = "Close player")
        }
    }
}

// Seek bar isolated in its own composable so only it recomposes on position updates (every 500 ms)
@Composable
private fun PositionSlider(
    controller: PlaybackController?,
    modifier: Modifier = Modifier
) {
    val currentPositionMs = controller?.currentPositionMs
    val durationMs = controller?.durationMs

    if (durationMs != null && durationMs > 0) {
        Slider(
            value = (currentPositionMs?.toFloat() ?: 0f) / (durationMs?.toFloat() ?: 1f),
            onValueChange = { fraction ->
                val ms = (fraction * (durationMs ?: 0)).toLong()
                controller?.seekTo(ms)
            },
            modifier = modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
            )
        )
    }
}

// Extracted content to avoid duplication between portrait/landscape
@Composable
private fun PlayerContent(
    currentTitle: String?,
    currentArtist: String?,
    isPlaying: Boolean?,
    controller: PlaybackController?,
    sleepTimerMinutes: Int,
    onSleepTimerChange: (Int) -> Unit,
    showLyrics: Boolean,
    lyricsLoading: Boolean,
    lyricsText: String?,
    onToggleLyrics: () -> Unit,
    titleMaxLines: Int
) {
    // Title and artist
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = currentTitle ?: "Unknown track",
            style = MaterialTheme.typography.headlineMedium,
            maxLines = titleMaxLines,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = currentArtist ?: "Unknown artist",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    // Seek bar - isolated recomposition
    PositionSlider(controller = controller)

    // Controls row
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { if (isPlaying == true) controller?.pause() else controller?.play() }) {
            Icon(
                if (isPlaying == true) CadenceIcons.Pause else Icons.Default.PlayArrow,
                contentDescription = if (isPlaying == true) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.primary
            )
        }
        IconButton(onClick = { controller?.previous() }) {
            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "Previous")
        }
        IconButton(onClick = { controller?.next() }) {
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "Next")
        }
    }

    // Sleep timer chips row
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center
    ) {
        listOf("Off", "15", "30", "60").forEach { label ->
            val minutes = if (label == "Off") 0 else label.toInt()
            val selected = sleepTimerMinutes == minutes
            Card(
                onClick = { onSleepTimerChange(minutes) },
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Text(
                    text = label,
                    modifier = Modifier.padding(8.dp),
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Sleep timer countdown + lyrics toggle
    val timerRemaining = controller?.sleepTimerRemainingMs ?: 0L
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (timerRemaining > 0L) {
            val mins = timerRemaining / 60000
            val secs = (timerRemaining % 60000) / 1000
            Text(
                text = "Sleep in %d:%02d".format(mins, secs),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.size(12.dp))
        }
        TextButton(onClick = onToggleLyrics) {
            Text(if (showLyrics) "Hide lyrics" else "Show lyrics")
        }
    }

    // Lyrics section (also shown when lyrics are missing, so the toggle gives feedback)
    if (showLyrics) {
        androidx.compose.material3.Card(
            modifier = Modifier.fillMaxWidth(),
            colors = androidx.compose.material3.CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Lyrics",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = androidx.compose.ui.Modifier.height(8.dp))
                if (lyricsLoading) {
                    Text(
                        text = "Loading lyrics…",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else if (lyricsText.isNullOrBlank()) {
                    Text(
                        text = "No lyrics found",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = lyricsText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
