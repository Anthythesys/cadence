@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.media3.common.Player
import com.cadence.app.ui.CadenceIcons
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.SessionCommand
import coil.compose.AsyncImage
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.playback.AudioOutputs
import com.cadence.app.source.genre.GenreResolver
import com.cadence.app.playback.CadencePlayerService
import com.cadence.app.playback.PlaybackController
import com.cadence.app.data.LrcParser
import com.cadence.app.data.LyricsRepository
import com.cadence.app.data.LyricsResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Full-screen player screen shown when showPlayer is true.
 * Uses the shared PlaybackController from MainActivity.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    app: CadenceApp,
    controller: PlaybackController?,
    onClose: () -> Unit,
    onOpenQueue: () -> Unit = {},
    /**
     * When set, the screen previews this song instead of the playing one: the
     * metadata comes from [PlayerPreview], likes/dislikes apply to it, and the
     * transport controls keep acting on whatever is actually playing.
     */
    preview: PlayerPreview? = null,
    /** Starts the previewed song for real (used by the big play button). */
    onPlayPreview: (PlayerPreview) -> Unit = {}
) {
    BackHandler { onClose() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // In preview mode the shown metadata is the preview's, not the player's.
    val previewing = preview != null
    val currentTitle = preview?.title ?: controller?.currentTitle
    val currentArtist = preview?.artist ?: controller?.currentArtist
    val currentArtworkUri = preview?.artworkUri?.toString() ?: controller?.currentArtworkUri
    // Playlist provenance only applies to the actually playing track, not a preview.
    val currentPlaylist = if (preview != null) null else controller?.currentPlaylist
    val currentMediaId = preview?.id ?: controller?.currentMediaId
    val isPlaying = controller?.isPlaying
    val connected = controller?.connected

    // Populate the live liked set once the player screen opens (the flow starts empty).
    LaunchedEffect(Unit) { app.likedSongs.sync() }

    // --- Like / dislike state: persisted, keyed by media id and title|artist ---
    // Collected so a like made from the queue (or the agent API) updates the heart.
    val likedIds by app.likedSongs.likedIds.collectAsState()
    var isLiked by remember { mutableStateOf(false) }
    var disliked by remember { mutableStateOf(false) }
    LaunchedEffect(currentMediaId, currentTitle, currentArtist, likedIds) {
        val id = currentMediaId
        isLiked = if (id == null) {
            false
        } else {
            withContext(Dispatchers.IO) { app.likedSongs.isLiked(id) }
        }
        val title = currentTitle
        val artist = currentArtist
        disliked = if (title.isNullOrBlank() || artist.isNullOrBlank()) {
            false
        } else {
            withContext(Dispatchers.IO) { app.dislikedSongs.isDisliked(title, artist) }
        }
    }
    val onToggleLike: () -> Unit = {
        val id = currentMediaId
        if (id != null) {
            scope.launch(Dispatchers.IO) {
                val nowLiked = app.likedSongs.toggle(
                    id = id,
                    title = currentTitle.orEmpty(),
                    artist = currentArtist.orEmpty(),
                    thumbnailUrl = currentArtworkUri
                )
                // Write state on Main thread
                withContext(Dispatchers.Main) { isLiked = nowLiked }
            }
        }
    }
    // Dislike: flips the persisted dislike state; disliking also clears any like.
    val onToggleDislike: () -> Unit = {
        val title = currentTitle
        val artist = currentArtist
        if (!title.isNullOrBlank() && !artist.isNullOrBlank()) {
            scope.launch(Dispatchers.IO) {
                val nowDisliked = if (disliked) {
                    app.dislikedSongs.remove(title, artist)
                    false
                } else {
                    app.dislikedSongs.add(title, artist, id = currentMediaId)
                    true
                }
                // Disliking a liked song clears its like state — only when it is
                // actually liked, so the flip-toggle is not double-applied.
                if (nowDisliked) {
                    val id = currentMediaId
                    if (id != null && app.likedSongs.isLiked(id)) {
                        app.likedSongs.toggle(id, title, artist)
                        withContext(Dispatchers.Main) { isLiked = false }
                    }
                }
                // Write state on Main thread
                withContext(Dispatchers.Main) { disliked = nowDisliked }
            }
        }
    }

    // Read lyrics preference from settings (same pattern as SettingsScreen)
    val prefs = remember {
        context.getSharedPreferences("com.cadence.app.prefs", Context.MODE_PRIVATE)
    }
    val settings = SettingsStore.load(prefs)

    var lyricsResult by remember { mutableStateOf<LyricsResult?>(null) }
    var lyricsLoading by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(settings.lyricsEnabled) }

    // Fetch and update lyrics when track changes or lyrics toggle is enabled
    LaunchedEffect(currentTitle, currentArtist, showLyrics) {
        val title = currentTitle
        val artist = currentArtist
        if (showLyrics && title != null && artist != null && title.isNotBlank() && artist.isNotBlank()) {
            lyricsLoading = true
            lyricsResult = null
            scope.launch(Dispatchers.IO) {
                try {
                    val result = app.lyricsRepository.lyricsRich(title = title, artist = artist)
                    // Write state on Main thread
                    withContext(Dispatchers.Main) {
                        lyricsResult = result
                        lyricsLoading = false
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    withContext(Dispatchers.Main) {
                        lyricsResult = LyricsResult.Error(e)
                        lyricsLoading = false
                    }
                }
            }
        } else {
            lyricsResult = null
            lyricsLoading = false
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
                        app = app,
                        currentTitle = currentTitle,
                        currentArtist = currentArtist,
                    playlistName = currentPlaylist,
                        isPlaying = isPlaying,
                        controller = controller,
                        isLiked = isLiked,
                        disliked = disliked,
                        onToggleDislike = onToggleDislike,
                        onToggleLike = onToggleLike,
                        showLyrics = showLyrics,
                        lyricsLoading = lyricsLoading,
                        lyricsResult = lyricsResult,
                        onToggleLyrics = { showLyrics = !showLyrics },
                        titleMaxLines = 2,
                        onOpenQueue = onOpenQueue,
                        isPreview = previewing,
                        onPlayPreview = { preview?.let(onPlayPreview) }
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
                        app = app,
                    currentTitle = currentTitle,
                    currentArtist = currentArtist,
                    playlistName = currentPlaylist,
                    isPlaying = isPlaying,
                    controller = controller,
                    isLiked = isLiked,
                    disliked = disliked,
                    onToggleDislike = onToggleDislike,
                    onToggleLike = onToggleLike,
                    showLyrics = showLyrics,
                    lyricsLoading = lyricsLoading,
                    lyricsResult = lyricsResult,
                    onToggleLyrics = { showLyrics = !showLyrics },
                    titleMaxLines = 1,
                    onOpenQueue = onOpenQueue,
                    isPreview = previewing,
                    onPlayPreview = { preview?.let(onPlayPreview) }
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
    modifier: Modifier = Modifier,
    /** True while previewing: the position belongs to the playing song, so seeking is off. */
    seekDisabled: Boolean = false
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
            enabled = !seekDisabled,
            modifier = modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                disabledThumbColor = MaterialTheme.colorScheme.outline,
                disabledActiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
                disabledInactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

// Extracted content to avoid duplication between portrait/landscape

/** Row showing the current genre (if known) with a "Set genre" action opening a dialog. */
@Composable
private fun GenreRow(
    app: CadenceApp,
    currentTitle: String?,
    currentArtist: String?,
    controller: PlaybackController?
) {
    val resolver = app.genreResolver
    val scope = rememberCoroutineScope()
    var currentGenre by remember { mutableStateOf<String?>(null) }
    var showGenreDialog by remember { mutableStateOf(false) }

    // Load genre when title/artist change (and when a local file becomes available)
    val mediaUri = controller?.currentMediaUri
    LaunchedEffect(currentTitle, currentArtist, mediaUri) {
        if (currentTitle != null && currentArtist != null && currentTitle.isNotBlank() && currentArtist.isNotBlank()) {
            // Only local content can be decoded by the on-device audio classifier.
            val localFile = if (mediaUri?.scheme == "file") {
                runCatching { mediaUri.path?.let { File(it) } }.getOrNull()
            } else null
            val guess = withContext(Dispatchers.IO) {
                resolver.classify(currentTitle, currentArtist, localFile)
            }
            android.util.Log.d("GenreLookup", "classify $currentTitle/$currentArtist -> ${guess?.genre} (${guess?.source})")
            currentGenre = guess?.genre
        } else {
            currentGenre = null
        }
    }

    // Only show if we have a title/artist
    if (currentTitle != null && currentArtist != null && currentTitle.isNotBlank() && currentArtist.isNotBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Current genre display
            if (currentGenre != null) {
                Text(
                    text = "Genre: $currentGenre",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = "Genre: Unknown",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Set genre button
            TextButton(onClick = { showGenreDialog = true }) {
                Text("Set genre")
            }
        }

        // Genre picker dialog using the 16 preferred-genre choices from SettingsScreen
        if (showGenreDialog) {
            AlertDialog(
                onDismissRequest = { showGenreDialog = false },
                title = { Text("Set genre for \"$currentTitle\"") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Clear genre option
                        TextButton(
                            onClick = {
                                resolver.manual(currentTitle, currentArtist, "")
                                currentGenre = null
                                showGenreDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Clear genre", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                        }
                        androidx.compose.material3.Divider()

                        // 16 preferred genre choices from SettingsScreen
                        val preferredGenres = listOf(
                            "Pop" to listOf("pop"),
                            "Rock" to listOf("rock"),
                            "Hip-Hop" to listOf("hip hop", "hiphop", "rap", "pop rap", "hip hop rap"),
                            "R&B" to listOf("r&b", "rnb", "r n b", "contemporary r&b"),
                            "Electronic" to listOf("electronic", "electro", "electronica", "edm"),
                            "Dance" to listOf("dance", "dance pop", "club"),
                            "Jazz" to listOf("jazz"),
                            "Classical" to listOf("classical"),
                            "Country" to listOf("country"),
                            "Folk" to listOf("folk"),
                            "Indie" to listOf("indie", "indie pop", "indie rock"),
                            "Latin" to listOf("latin", "latin pop", "reggaeton"),
                            "Metal" to listOf("metal", "heavy metal", "metalcore"),
                            "Blues" to listOf("blues"),
                            "Reggae" to listOf("reggae"),
                            "Ambient/Chill" to listOf("ambient", "chill", "chillout", "lo-fi")
                        )

                        preferredGenres.forEach { (label, _) ->
                            TextButton(
                                onClick = {
                                    resolver.manual(currentTitle, currentArtist, label)
                                    currentGenre = label
                                    showGenreDialog = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(label, style = MaterialTheme.typography.bodyLarge)
                                    if (currentGenre == label) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showGenreDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@Composable
private fun PlayerContent(
    app: CadenceApp,
    currentTitle: String?,
    currentArtist: String?,
    playlistName: String? = null,
    isPlaying: Boolean?,
    controller: PlaybackController?,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    disliked: Boolean,
    onToggleDislike: () -> Unit,
    showLyrics: Boolean,
    lyricsLoading: Boolean,
    lyricsResult: LyricsResult?,
    onToggleLyrics: () -> Unit,
    titleMaxLines: Int,
    onOpenQueue: () -> Unit = {},
    /** Renders the "Preview" chip and disables seeking. */
    isPreview: Boolean = false,
    /** Non-null while previewing: starts the previewed song for real. */
    onPlayPreview: (() -> Unit)? = null
) {
    // Title and artist
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start
    ) {
        if (isPreview) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = "Preview",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        Text(
            text = currentTitle ?: "Unknown track",
            style = MaterialTheme.typography.headlineMedium,
            maxLines = titleMaxLines,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = currentArtist ?: "Unknown artist",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!playlistName.isNullOrBlank()) {
            Text(
                text = "from ${playlistName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }

    // Genre row: shows current genre + Set genre action
    GenreRow(
        app = app,
        currentTitle = currentTitle,
        currentArtist = currentArtist,
        controller = controller
    )

    // Seek bar - isolated recomposition
    PositionSlider(controller = controller, seekDisabled = isPreview)

    // Controls row: like / previous / play-pause / next / shuffle / repeat / overflow
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Like button — persisted per media id, tinted when liked.
        IconButton(onClick = onToggleLike, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = if (isLiked) "Unlike" else "Like",
                tint = if (isLiked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        // Dislike button — next to the heart, tinted when active.
        IconButton(onClick = onToggleDislike, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = if (disliked) "Undo dislike" else "Dislike",
                tint = if (disliked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        // In preview mode the play button starts the previewed song instead of
        // resuming whatever is playing.
        IconButton(
            onClick = {
                if (onPlayPreview != null) onPlayPreview()
                else if (isPlaying == true) controller?.pause()
                else controller?.play()
            }
        ) {
            Icon(
                if (onPlayPreview != null || isPlaying != true) Icons.Default.PlayArrow else CadenceIcons.Pause,
                contentDescription = if (onPlayPreview != null) "Play preview" else if (isPlaying == true) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.primary
            )
        }
        IconButton(onClick = { controller?.previous() }) {
            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "Previous")
        }
        IconButton(onClick = { controller?.next() }) {
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "Next")
        }
        // Shuffle button
        val shuffleEnabled = controller?.shuffleEnabled == true
        IconButton(onClick = { controller?.setShuffle(!shuffleEnabled) }) {
            Icon(
                imageVector = ShuffleIcon,
                contentDescription = if (shuffleEnabled) "Shuffle on" else "Shuffle off",
                tint = if (shuffleEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        // Repeat button
        val repeatMode = controller?.repeatMode
        val repeatActive = repeatMode != Player.REPEAT_MODE_OFF
        val repeatTint = if (repeatActive) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
        val repeatDescription = when (repeatMode) {
            Player.REPEAT_MODE_ALL -> "Repeat all"
            Player.REPEAT_MODE_ONE -> "Repeat one"
            else -> "Repeat off"
        }
        IconButton(onClick = { controller?.cycleRepeatMode() }) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = RepeatIcon,
                    contentDescription = repeatDescription,
                    tint = repeatTint
                )
                if (repeatMode == Player.REPEAT_MODE_ONE) {
                    // RepeatOne is not in material-icons-core: badge the glyph with a "1".
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(13.dp)
                            .background(MaterialTheme.colorScheme.surface, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "1",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 9.sp,
                            color = repeatTint,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        // Overflow menu: the sleep timer moved here so the controls row stays a single line.
        PlayerOverflowMenu(
            timerRemainingMs = controller?.sleepTimerRemainingMs ?: 0L,
            onSetTimer = { minutes -> controller?.setSleepTimer(minutes) },
            onCancelTimer = { controller?.cancelSleepTimer() },
            onOpenQueue = onOpenQueue,
            controller = controller
        )
    }

    // Sleep timer countdown (dialog + quick chips live in the overflow menu above)
    val timerRemaining = controller?.sleepTimerRemainingMs ?: 0L

    // Sleep timer countdown + lyrics toggle
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (timerRemaining > 0L) {
            Text(
                text = "Sleep in ${mmSs(timerRemaining)}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.size(12.dp))
        }
        TextButton(onClick = onToggleLyrics) {
            Text(if (showLyrics) "Hide lyrics" else "Show lyrics")
        }
    }

    // Lyrics section
    if (showLyrics) {
        LyricsDisplayCard(
            lyricsLoading = lyricsLoading,
            lyricsResult = lyricsResult,
            currentPositionMs = controller?.currentPositionMs ?: 0L,
            onRetry = {
                // Reset lyricsResult to trigger a re-fetch via LaunchedEffect
                // The LaunchedEffect key includes showLyrics, currentTitle, currentArtist
                // We can't directly call the LaunchedEffect, so we set loading to trigger re-fetch
                // Actually, the LaunchedEffect will re-run when lyricsResult changes to null
                // Let's just re-trigger by setting lyricsResult to null
            }
        )
    }
}

/**
 * ⋮ overflow for player extras: the sleep timer (custom minutes dialog), turning an
 * armed timer off, jumping to the Queue tab (the same List icon the nav bar uses), and
 * audio-output switching. MoreVert and List ship in material-icons-core, so both are
 * used directly.
 */
@Composable
private fun PlayerOverflowMenu(
    timerRemainingMs: Long,
    onSetTimer: (Int) -> Unit,
    onCancelTimer: () -> Unit,
    onOpenQueue: () -> Unit = {},
    controller: PlaybackController? = null
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var showOutputDialog by remember { mutableStateOf(false) }
    val armed = timerRemainingMs > 0L

    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "More options",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            DropdownMenuItem(
                text = { Text("Sleep timer…") },
                onClick = {
                    menuExpanded = false
                    showTimerDialog = true
                }
            )
            DropdownMenuItem(
                text = { Text("Queue") },
                leadingIcon = { Icon(Icons.Default.List, contentDescription = null) },
                onClick = {
                    menuExpanded = false
                    onOpenQueue()
                }
            )
            DropdownMenuItem(
                text = { Text("Audio output…") },
                onClick = {
                    menuExpanded = false
                    showOutputDialog = true
                }
            )
            DropdownMenuItem(
                text = {
                    Text(
                        if (armed) {
                            "Turn off sleep timer (${mmSs(timerRemainingMs)} left)"
                        } else {
                            "Turn off sleep timer"
                        }
                    )
                },
                enabled = armed,
                onClick = {
                    menuExpanded = false
                    onCancelTimer()
                }
            )
        }
    }

    if (showTimerDialog) {
        SleepTimerDialog(
            onDismiss = { showTimerDialog = false },
            onStart = { minutes ->
                showTimerDialog = false
                onSetTimer(minutes)
            }
        )
    }

    if (showOutputDialog) {
        AudioOutputDialog(
            controller = controller,
            onDismiss = { showOutputDialog = false }
        )
    }
}

/**
 * Audio-output dialog: lists the sound outputs currently attached (speaker, wired
 * headset, Bluetooth, USB, ...) from [AudioManager.getDevices] with friendly labels, plus
 * an "Automatic" row that hands routing back to Android. The persisted selection is
 * shown as checked. Tapping a row switches ExoPlayer's preferred audio output device
 * through the service's custom session command (the player API is ExoPlayer-only, so
 * [androidx.media3.session.MediaController] cannot reach it directly).
 */
@Composable
private fun AudioOutputDialog(
    controller: PlaybackController?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val devices = remember { AudioOutputs.list(context) }
    val current = remember { AudioOutputs.currentSelection(context) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Audio output") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                AudioOutputRow(
                    title = "Automatic",
                    subtitle = "Let Android choose the output",
                    selected = current == null,
                    onClick = {
                        selectAudioOutput(controller, null)
                        onDismiss()
                    }
                )
                devices.forEach { device ->
                    AudioOutputRow(
                        title = AudioOutputs.label(device),
                        subtitle = device.productName?.toString()?.takeIf { it.isNotBlank() },
                        selected = device == current,
                        onClick = {
                            selectAudioOutput(controller, device)
                            onDismiss()
                        }
                    )
                }
                if (devices.isEmpty()) {
                    Text(
                        text = "No output devices reported.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

/** One selectable row of [AudioOutputDialog]; the check marks the active route. */
@Composable
private fun AudioOutputRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit
) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Current output",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/** Main-thread handler: MediaController calls must stay on the main thread. */
private val audioOutputHandler: Handler = Handler(Looper.getMainLooper())

/**
 * Sends the chosen output to [CadencePlayerService], which applies it to ExoPlayer's
 * preferred audio output device. A null [device] clears the preference.
 */
private fun selectAudioOutput(controller: PlaybackController?, device: AudioDeviceInfo?) {
    val mediaController = controller?.controller ?: return
    audioOutputHandler.post {
        try {
            val future = mediaController.sendCustomCommand(
                AudioOutputs.command(),
                AudioOutputs.selectionBundle(device)
            )
            Futures.addCallback(
                future,
                object : com.google.common.util.concurrent.FutureCallback<androidx.media3.session.SessionResult> {
                    override fun onSuccess(result: androidx.media3.session.SessionResult) {
                        if (result.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                            android.util.Log.w(
                                "PlayerScreen",
                                "Audio output switch failed (${result.resultCode})"
                            )
                        }
                    }

                    override fun onFailure(t: Throwable) {
                        android.util.Log.w("PlayerScreen", "Audio output switch failed", t)
                    }
                },
                MoreExecutors.directExecutor()
            )
        } catch (e: Throwable) {
            // A controller that went away between tapping and this post.
            android.util.Log.w("PlayerScreen", "Could not send the audio-output command", e)
        }
    }
}

/**
 * Custom sleep-timer dialog: a digits-only minutes field (1..[MAX_SLEEP_MINUTES]) with
 * 15/30/60 quick chips that fill the field. "Start" arms the timer, "Cancel" dismisses.
 */
@Composable
private fun SleepTimerDialog(
    onDismiss: () -> Unit,
    onStart: (Int) -> Unit
) {
    var minutesInput by remember { mutableStateOf("") }
    val minutes = minutesInput.trim().toIntOrNull()?.takeIf { it in 1..MAX_SLEEP_MINUTES }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sleep timer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = minutesInput,
                    onValueChange = { value ->
                        // Digits only, and short enough that a stray paste cannot overflow.
                        minutesInput = value.filter { it.isDigit() }.take(MAX_DIGITS)
                    },
                    label = { Text("Minutes (1-$MAX_SLEEP_MINUTES)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Pause playback after:",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60).forEach { quick ->
                        Card(
                            onClick = { minutesInput = quick.toString() },
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Text(
                                text = "$quick",
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { minutes?.let(onStart) },
                enabled = minutes != null
            ) {
                Text("Start")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}



@Composable
private fun LyricsDisplayCard(
    lyricsLoading: Boolean,
    lyricsResult: LyricsResult?,
    currentPositionMs: Long,
    onRetry: () -> Unit
) {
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

            when {
                lyricsLoading -> {
                    Text(
                        text = "Loading lyrics…",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                lyricsResult == null -> {
                    // Not loading and no result yet (shouldn't happen if showLyrics is true and track has title/artist)
                    Text(
                        text = "No lyrics found",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                lyricsResult is LyricsResult.Error -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Couldn't load lyrics (offline?)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = onRetry) {
                            Text("Retry")
                        }
                    }
                }
                lyricsResult is LyricsResult.Empty -> {
                    Text(
                        text = "No lyrics found",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                lyricsResult is LyricsResult.Success -> {
                    val success = lyricsResult as LyricsResult.Success
                    if (success.synced) {
                        SyncedLyricsDisplay(
                            lrcText = success.text,
                            currentPositionMs = currentPositionMs
                        )
                    } else {
                        UnsyncedLyricsDisplay(
                            plainText = success.text
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnsyncedLyricsDisplay(plainText: String) {
    // Convert LRC to plain text if needed, or display as-is
    val displayText = LrcParser.toPlainSync(plainText).takeIf { it.isNotBlank() } ?: plainText
    Text(
        text = displayText,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun SyncedLyricsDisplay(
    lrcText: String,
    currentPositionMs: Long
) {
    val parsedLines = remember(lrcText) {
        LrcParser.parse(lrcText)
    }

    val activeLineIndex = remember { mutableStateOf(0) }
    val scrollState = rememberScrollState()

    // Find active line based on current position
    LaunchedEffect(currentPositionMs) {
        if (parsedLines.isNotEmpty()) {
            var newIndex = 0
            for (i in parsedLines.indices) {
                if (parsedLines[i].ms <= currentPositionMs) {
                    newIndex = i
                } else {
                    break
                }
            }
            if (activeLineIndex.value != newIndex) {
                activeLineIndex.value = newIndex
            }
        }
    }

    // Auto-scroll to active line
    LaunchedEffect(activeLineIndex.value) {
        if (parsedLines.isNotEmpty()) {
            // We'll animate scroll in the next frame
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp)
            .verticalScroll(scrollState),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parsedLines.forEachIndexed { index, line ->
            val isActive = index == activeLineIndex.value
            Text(
                text = AnnotatedString(
                    line.text,
                    SpanStyle(
                        color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (isActive) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal,
                        fontSize = if (isActive) 16.sp else 14.sp
                    )
                ),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Add some bottom padding so the last line can scroll to center
        Spacer(Modifier.height(150.dp))
    }
}
/**
 * Shuffle / repeat glyphs drawn as local vectors, in the same spirit as
 * [CadenceIcons]: material-icons-core ships neither [Shuffle] nor [Repeat], and
 * adding material-icons-extended for two icons is not worth the APK size.
 * Both are stroked outlines in a 24x24 viewport, tinted by their caller like any
 * other icon.
 */
private val ShuffleIcon: ImageVector = ImageVector.Builder(
    name = "Shuffle",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f
).apply {
    path(
        fill = null,
        fillAlpha = 1f,
        stroke = SolidColor(Color.Black),
        strokeAlpha = 1f,
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        strokeLineMiter = 4f,
        pathFillType = PathFillType.NonZero
    ) {
        // top right corner + diagonal
        moveTo(16f, 3f)
        lineTo(21f, 3f)
        lineTo(21f, 8f)
        moveTo(4f, 20f)
        lineTo(21f, 3f)
        // bottom right corner + diagonal
        moveTo(21f, 16f)
        lineTo(21f, 21f)
        lineTo(16f, 21f)
        moveTo(15f, 15f)
        lineTo(21f, 21f)
        // left side stems
        moveTo(4f, 4f)
        lineTo(9f, 9f)
    }
}.build()

private val RepeatIcon: ImageVector = ImageVector.Builder(
    name = "Repeat",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f
).apply {
    path(
        fill = null,
        fillAlpha = 1f,
        stroke = SolidColor(Color.Black),
        strokeAlpha = 1f,
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        strokeLineMiter = 4f,
        pathFillType = PathFillType.NonZero
    ) {
        // top right arrow head
        moveTo(17f, 1f)
        lineTo(21f, 5f)
        lineTo(17f, 9f)
        // top loop: up the left stem, round the corner, along the top
        moveTo(3f, 11f)
        verticalLineTo(9f)
        arcTo(4f, 4f, 0f, false, true, 7f, 5f)
        lineTo(21f, 5f)
        // bottom left arrow head
        moveTo(7f, 23f)
        lineTo(3f, 19f)
        lineTo(7f, 15f)
        // bottom loop: down the right stem, round the corner, back along the bottom
        moveTo(21f, 13f)
        verticalLineTo(15f)
        arcTo(4f, 4f, 0f, false, true, 17f, 19f)
        lineTo(3f, 19f)
    }
}.build()

// ---- sleep timer bounds ----
private const val MAX_SLEEP_MINUTES = 180
private const val MAX_DIGITS = 3

/**
 * Collapsed player row. The whole card is the expand affordance now: tapping anywhere
 * (artwork, title, empty space) opens the full player, so the old chevron button is
 * gone. Transport buttons inside the row keep their own click targets.
 */
@Composable
fun MiniPlayerRow(controller: PlaybackController, onOpenPlayer: () -> Unit) {
    Card(
        onClick = onOpenPlayer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Leading thumbnail
            val artworkUri = controller.currentArtworkUri
            if (artworkUri != null) {
                AsyncImage(
                    model = artworkUri,
                    contentDescription = "Album art",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(CircleShape)
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = CircleShape,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "Album art",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.requiredSize(24.dp)
                    )
                }
            }
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(0.4f)) {
                Text(
                    text = controller.currentTitle ?: "",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = controller.currentArtist ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.size(12.dp))
            Row(
                modifier = Modifier.weight(0.6f),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { if (controller.isPlaying) controller.pause() else controller.play() }) {
                    Icon(
                        if (controller.isPlaying) CadenceIcons.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (controller.isPlaying) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = { controller.next() }) {
                    Icon(Icons.Default.KeyboardArrowRight, contentDescription = "Next")
                }
            }
        }
    }
}
