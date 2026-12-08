@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.config.normalizePreferences
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.PlaylistSong
import com.cadence.app.source.spotify.SpotifyApi
import com.cadence.app.source.spotify.SpotifyTrack
import com.cadence.app.ui.SpotifyAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Base64
import java.util.Random

private const val PREFERENCES_FILE = "com.cadence.app.prefs"

private val AUDIO_QUALITIES = listOf("low", "medium", "high", "lossless")

/**
 * One selectable genre chip. [label] is what the user sees; [keys] are the lowercase
 * values persisted to settings (a single chip can match more than one real genre,
 * e.g. "Ambient/Chill" covers both "ambient" and "chill").
 */
private data class GenreChoice(val label: String, val keys: List<String>)

/** Fixed mainstream genre set offered in Settings → Listening Preferences. */
private val PREFERRED_GENRE_CHOICES = listOf(
    GenreChoice("Pop", listOf("pop")),
    GenreChoice("Rock", listOf("rock")),
    GenreChoice("Hip-Hop", listOf("hip hop", "hiphop", "rap", "pop rap", "hip hop rap")),
    GenreChoice("R&B", listOf("r&b", "rnb", "r n b", "contemporary r&b")),
    GenreChoice("Electronic", listOf("electronic", "electro", "electronica", "edm")),
    GenreChoice("Dance", listOf("dance", "dance pop", "club")),
    GenreChoice("Jazz", listOf("jazz")),
    GenreChoice("Classical", listOf("classical")),
    GenreChoice("Country", listOf("country")),
    GenreChoice("Folk", listOf("folk")),
    GenreChoice("Indie", listOf("indie", "indie pop", "indie rock")),
    GenreChoice("Latin", listOf("latin", "latin pop", "reggaeton")),
    GenreChoice("Metal", listOf("metal", "heavy metal", "metalcore")),
    GenreChoice("Blues", listOf("blues")),
    GenreChoice("Reggae", listOf("reggae")),
    GenreChoice("Ambient/Chill", listOf("ambient", "chill", "chillout", "lo-fi"))
)

/**
 * Settings tab: controls for all [AppSettings] knobs plus the 6 new player/UX settings.
 * Theme change takes effect immediately — MainActivity reads prefs on recomposition.
 */
@Composable
fun SettingsScreen(
    app: CadenceApp,
    snackbarHostState: SnackbarHostState,
    onThemeModeChange: (String) -> Unit = {},
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember {
        context.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
    }
    var settings by remember { mutableStateOf(SettingsStore.load(prefs)) }
    var showSaved by remember { mutableStateOf(false) }
    var themeMode by remember { mutableStateOf(SettingsStore.load(prefs).themeMode) }
    var isSyncing by remember { mutableStateOf(false) }
    var lastSyncSummary by remember { mutableStateOf<String?>(null) }

    // Refresh Spotify fields when returning from OAuth flow (lifecycle ON_RESUME)
    val activity = (LocalContext.current as? ComponentActivity)
    DisposableEffect(Unit) {
        if (activity != null) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val freshSettings = SettingsStore.load(prefs)
                    // Only update Spotify-related fields to avoid clobbering in-progress edits
                    settings = settings.copy(
                        spotifyClientId = freshSettings.spotifyClientId,
                        spotifyAccessToken = freshSettings.spotifyAccessToken
                    )
                }
            }
            activity.lifecycle.addObserver(observer)
            onDispose {
                activity.lifecycle.removeObserver(observer)
            }
        } else {
            onDispose {}
        }
    }

    // Theme mode change callback — updates MainActivity theme immediately
    fun applyThemeMode(newMode: String) {
        val editor = prefs.edit()
        settings = settings.copy(themeMode = newMode)
        SettingsStore.save(editor, settings)
        editor.apply()
        themeMode = newMode
        onThemeModeChange(newMode)
        scope.launch {
            snackbarHostState.showSnackbar("Theme changed to $newMode")
        }
    }

    fun persist(new: AppSettings) {
        settings = new
        val editor = prefs.edit()
        SettingsStore.save(editor, new)
        editor.apply()
        showSaved = true
    }

    LaunchedEffect(showSaved) {
        if (showSaved) {
            delay(2500L)
            showSaved = false
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 16.dp,
            vertical = 16.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (onClose != null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close settings")
                    }
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item {
            SectionHeader("Model")
        }
        item {
            SettingsCard {
                SettingSliderRow(
                    label = "Model temperature",
                    value = settings.modelTemperature
                ) { persist(settings.copy(modelTemperature = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSliderRow(
                    label = "Novelty weight",
                    value = settings.noveltyWeight
                ) { persist(settings.copy(noveltyWeight = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSliderRow(
                    label = "Freshness weight",
                    value = settings.freshnessWeight
                ) { persist(settings.copy(freshnessWeight = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSliderRow(
                    label = "Diversity weight",
                    value = settings.diversityWeight
                ) { persist(settings.copy(diversityWeight = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }

        item {
            SectionHeader("Playback & queue")
        }
        item {
            SettingsCard {
                SettingStepperRow(
                    label = "Max consecutive errors",
                    subtitle = "Give up after this many stream failures",
                    value = settings.maxConsecutiveErrors,
                    min = 0,
                    max = 8
                ) { persist(settings.copy(maxConsecutiveErrors = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Resolution retries",
                    subtitle = "Extra URL resolution attempts per track",
                    value = settings.resolutionRetryCount,
                    min = 0,
                    max = 8
                ) { persist(settings.copy(resolutionRetryCount = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Stream cache TTL",
                    subtitle = "Minutes to keep resolved stream URLs",
                    value = settings.streamCacheTtlMinutes,
                    min = 0,
                    max = 120
                ) { persist(settings.copy(streamCacheTtlMinutes = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Queue lookahead",
                    subtitle = "Tracks ranked ahead of the current one",
                    value = settings.queueLookahead,
                    min = 0,
                    max = 20
                ) { persist(settings.copy(queueLookahead = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Sleep timer minutes",
                    subtitle = "0 = off; sets timer when selected",
                    value = settings.sleepTimerMinutes,
                    min = 0,
                    max = 60
                ) { persist(settings.copy(sleepTimerMinutes = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }

        item {
            SectionHeader("General")
        }
        item {
            SettingsCard {
                // Theme mode segment buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Theme", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ThemeChip(
                        selected = themeMode == "system",
                        onSelect = { applyThemeMode("system") },
                        label = { Text("System") }
                    )
                    ThemeChip(
                        selected = themeMode == "light",
                        onSelect = { applyThemeMode("light") },
                        label = { Text("Light") }
                    )
                    ThemeChip(
                        selected = themeMode == "dark",
                        onSelect = { applyThemeMode("dark") },
                        label = { Text("Dark") }
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Auto queue",
                    subtitle = "Keep the queue filled with fresh picks",
                    checked = settings.autoQueueEnabled
                ) { persist(settings.copy(autoQueueEnabled = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Local first",
                    subtitle = "Prefer local files over online streams",
                    checked = settings.localFirst
                ) { persist(settings.copy(localFirst = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Lock screen controls",
                    subtitle = "Show playback controls on the lock screen",
                    checked = settings.enableLockScreenControls
                ) { persist(settings.copy(enableLockScreenControls = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Lyrics",
                    subtitle = "Fetch lyric text from LRCLIB",
                    checked = settings.lyricsEnabled
                ) { persist(settings.copy(lyricsEnabled = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingQualityRow(selected = settings.audioQuality) {
                    persist(settings.copy(audioQuality = it))
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }

        item {
            SectionHeader("Listening Preferences")
        }
        item {
            SettingsCard {
                ListeningPreferencesCard(settings = settings) { new ->
                    persist(new)
                }
            }
        }

        item {
            SectionHeader("Spotify")
        }
        item {
            SettingsCard {
                var clientId by remember { mutableStateOf(settings.spotifyClientId) }
                OutlinedTextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    label = { Text("Spotify Client ID") },
                    placeholder = { Text("e.g. 4f2a...32 hex chars") },
                    supportingText = {
                        Column {
                            Text(
                                text = "From developer.spotify.com/dashboard",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Not a URL — this is your 32‑char client ID",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done
                    )
                )
                Text(
                    text = "Redirect URI (register in dashboard): ${SpotifyAuth.SPOTIFY_REDIRECT_URI}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                TextButton(
                    onClick = {
                        val newSettings = settings.copy(spotifyClientId = clientId)
                        persist(newSettings)
                        startSpotifyOAuth(context, clientId, scope, snackbarHostState, prefs)
                    },
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Connect Spotify", style = MaterialTheme.typography.titleSmall)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                // Sync Now section
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isSyncing) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        }
                        TextButton(
                            onClick = {
                                if (settings.spotifyAccessToken.isBlank()) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Connect Spotify first")
                                    }
                                    return@TextButton
                                }
                                isSyncing = true
                                lastSyncSummary = null
                                scope.launch(Dispatchers.IO) {
                                    val freshPrefs = context.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
                                    val freshSettings = SettingsStore.load(freshPrefs)
                                    val token = freshSettings.spotifyAccessToken
                                    if (token.isBlank()) {
                                        withContext(Dispatchers.Main) {
                                            isSyncing = false
                                            scope.launch { snackbarHostState.showSnackbar("Connect Spotify first") }
                                        }
                                        return@launch
                                    }
                                    val api = SpotifyApi()
                                    var totalTracks = 0
                                    var totalPlaylists = 0
                                    val repo = app.playlistRepository
                                    
                                    // Sync Liked Songs
                                    val likedTracks = api.likedTracks(token)
                                    if (likedTracks.isNotEmpty()) {
                                        val songs = repo.spotifySongsToLocal(likedTracks, emptyMap())
                                        val coverUrl = likedTracks.firstOrNull()?.thumbnailUrl
                                        repo.importSpotify("Liked Songs (Spotify)", songs, coverUrl)
                                        totalTracks += songs.size
                                        totalPlaylists++
                                    }
                                    
                                    // Sync Playlists
                                    val playlists = api.playlists(token)
                                    for (playlist in playlists) {
                                        val tracks = api.playlistTracks(token, playlist.id)
                                        if (tracks.isNotEmpty()) {
                                            val songs = repo.spotifySongsToLocal(tracks, emptyMap())
                                            repo.importSpotify(playlist.name, songs, playlist.thumbnailUrl)
                                            totalTracks += songs.size
                                            totalPlaylists++
                                        }
                                    }
                                    
                                    withContext(Dispatchers.Main) {
                                        isSyncing = false
                                        if (totalTracks == 0 && totalPlaylists == 0) {
                                            lastSyncSummary = "No Spotify content found — token may have expired"
                                            scope.launch { snackbarHostState.showSnackbar("No Spotify content found — token may have expired") }
                                        } else {
                                            val summary = "Synced $totalTracks tracks into $totalPlaylists playlists"
                                            lastSyncSummary = summary
                                            scope.launch { snackbarHostState.showSnackbar(summary) }
                                        }
                                    }
                                }
                            },
                            enabled = !isSyncing && settings.spotifyAccessToken.isNotBlank(),
                            modifier = Modifier.padding(vertical = 12.dp).weight(1f)
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text("Sync Now", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                        if (settings.spotifyAccessToken.isBlank() && !isSyncing) {
                            Text(
                                "Connect Spotify first",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    lastSyncSummary?.let { summary ->
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        persist(AppSettings())
                        scope.launch {
                            snackbarHostState.showSnackbar("Settings reset to defaults")
                        }
                    }
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Reset to defaults")
                }
                if (showSaved) {
                    Spacer(Modifier.size(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = "Saved",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
    }
}

/** Uppercase-style section heading used above each settings card. */
@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
}

/** Tonal card wrapper for a group of related settings rows. */
@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            content()
        }
    }
}

/** 0..1 slider row with a live value readout. */
@Composable
private fun SettingSliderRow(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = String.format("%.2f", value),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f
        )
    }
}

/** Minus/plus stepper row bounded by [min] and [max]. */
@Composable
private fun SettingStepperRow(
    label: String,
    subtitle: String,
    value: Int,
    min: Int,
    max: Int,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(8.dp))
        FilledTonalButton(
            onClick = { onChange((value - 1).coerceAtLeast(min)) },
            enabled = value > min
        ) {
            Text(
                text = "−",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
        Spacer(Modifier.size(8.dp))
        Text(
            text = "$value",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.width(40.dp),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.size(8.dp))
        FilledTonalButton(
            onClick = { onChange((value + 1).coerceAtMost(max)) },
            enabled = value < max
        ) {
            Text(
                text = "+",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

/** Described toggle row. */
@Composable
private fun SettingSwitchRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** FilterChip selector for the audio quality string. */
@Composable
private fun SettingQualityRow(
    selected: String,
    onSelect: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Text(
            text = "Audio quality",
            style = MaterialTheme.typography.titleSmall
        )
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AUDIO_QUALITIES.forEach { quality ->
                FilterChip(
                    selected = quality == selected,
                    onClick = { onSelect(quality) },
                    label = { Text(quality) }
                )
            }
        }
    }
}

/**
 * Preferred-genre chips plus add/remove preferred artists.
 *
 * Persists [AppSettings.preferredArtists] / [AppSettings.preferredGenres] as
 * normalized (trimmed + lowercased) strings via [onPersist]; empty inputs are
 * dropped and duplicates collapsed so the recommender matches deterministically.
 */
@Composable
private fun ListeningPreferencesCard(
    settings: AppSettings,
    onPersist: (AppSettings) -> Unit
) {
    var artistDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Text(
            text = "Preferred genres",
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = "Tracks in these genres are boosted in Home recommendations",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        PREFERRED_GENRE_CHOICES.chunked(4).forEach { rowChoices ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowChoices.forEach { choice ->
                    FilterChip(
                        selected = choice.keys.any { it in settings.preferredGenres },
                        onClick = {
                            val selected = choice.keys.any { it in settings.preferredGenres }
                            val updated = if (selected) {
                                settings.preferredGenres - choice.keys.toSet()
                            } else {
                                settings.preferredGenres + choice.keys
                            }
                            onPersist(
                                settings.copy(preferredGenres = normalizePreferences(updated))
                            )
                        },
                        label = { Text(choice.label) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        HorizontalDivider()

        Text(
            text = "Preferred artists",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp)
        )
        Text(
            text = if (settings.preferredArtists.isEmpty()) {
                "Add artists you love to shape recommendations"
            } else {
                "Tracks by these artists are boosted in Home recommendations"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = artistDraft,
                onValueChange = { artistDraft = it },
                label = { Text("Artist name") },
                placeholder = { Text("e.g. Daft Punk") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done
                )
            )
            FilledTonalButton(
                onClick = {
                    if (artistDraft.isNotBlank()) {
                        onPersist(
                            settings.copy(
                                preferredArtists = normalizePreferences(
                                    settings.preferredArtists + artistDraft
                                )
                            )
                        )
                        artistDraft = ""
                    }
                },
                enabled = artistDraft.isNotBlank()
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add")
            }
        }
        Spacer(Modifier.height(8.dp))

        // Removable chips (rows) for each saved preferred artist
        settings.preferredArtists.forEach { artist ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        onPersist(
                            settings.copy(
                                preferredArtists = settings.preferredArtists.filterNot { it == artist }
                            )
                        )
                    }
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Remove $artist",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 8.dp))
        }
    }
}

/** Chip for theme mode selection. */
@Composable
private fun ThemeChip(selected: Boolean, onSelect: () -> Unit, label: @Composable () -> Unit) {
    androidx.compose.material3.FilterChip(
        selected = selected,
        onClick = onSelect,
        label = label
    )
}

/** Generates PKCE challenge and launches Spotify OAuth URL via ACTION_VIEW. */
private fun startSpotifyOAuth(
    context: Context,
    clientId: String,
    scope: kotlinx.coroutines.CoroutineScope,
    snackbarHostState: SnackbarHostState,
    prefs: android.content.SharedPreferences
) {
    if (clientId.isBlank()) {
        scope.launch { snackbarHostState.showSnackbar("Enter a Client ID first") }
        return
    }
    val random = Random()
    val state = (0..15).map { "0123456789abcdef"[random.nextInt(16)] }.joinToString("")
    val verifierBytes = ByteArray(64)
    random.nextBytes(verifierBytes)
    val codeVerifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes).trim()
    val sha256 = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray())
    val codeChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256)
    // Persist pending state/verifier in prefs so MainActivity can verify on callback
    val editor = prefs.edit()
    editor.putString("spotify_oauth_state", state)
    editor.putString("spotify_oauth_verifier", codeVerifier)
    editor.apply()
    val redirectUri = Uri.encode(SpotifyAuth.SPOTIFY_REDIRECT_URI)
    val url = buildString {
        append("https://accounts.spotify.com/authorize?response_type=code")
        append("&client_id=").append(Uri.encode(clientId))
        append("&redirect_uri=").append(redirectUri)
        append("&state=").append(Uri.encode(state))
        append("&scope=user-library-read%20playlist-read-private%20playlist-read-collaborative")
        append("&code_challenge=").append(Uri.encode(codeChallenge))
        append("&code_challenge_method=S256")
    }
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
