@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.config.normalizePreferences
import com.cadence.app.update.UpdateChecker
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.PlaylistSong
import com.cadence.app.ui.SpotifyAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PREFERENCES_FILE = "com.cadence.app.prefs"

private val AUDIO_QUALITIES = listOf("low", "medium", "high", "lossless")

/**
 * Preset secondary colours offered in Settings → Appearance. Each entry is the
 * "#RRGGBB" hex persisted to [AppSettings.secondaryColorHex] plus the swatch label.
 */
private val SECONDARY_COLOR_PRESETS: List<Pair<String, String>> = listOf(
    "#6750A4" to "Purple",
    "#2962FF" to "Blue",
    "#2E7D32" to "Green",
    "#F9A825" to "Amber",
    "#C62828" to "Red",
    "#00796B" to "Teal",
    "#EF6C00" to "Orange",
    "#C2185B" to "Pink"
)

/** Diameter of one secondary-colour swatch dot. */
private val COLOR_SWATCH_SIZE = 36.dp

/** Swatches laid out per row in [SecondaryColorRow] (narrow screens stay readable). */
private const val SECONDARY_COLORS_PER_ROW = 5

private val HEX_COLOR = Regex("^#?[0-9a-fA-F]{6}$")

/** Parse a "#RRGGBB"/"RRGGBB" string into an opaque [Color]; null when malformed. */
private fun parseHexColor(hex: String?): Color? {
    val raw = hex?.trim() ?: return null
    if (!HEX_COLOR.matches(raw)) return null
    return Color(0xFF000000L or raw.removePrefix("#").toLong(16))
}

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
 * Settings tab: controls for the remaining [AppSettings] knobs (playback, theme,
 * lyrics, audio quality, listening preferences) plus Spotify sync.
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
    // Full-screen Spotify sign-in (WebView); when set, replaces the whole screen.
    var showSpotifyConnect by remember { mutableStateOf(false) }
    var themeMode by remember { mutableStateOf(SettingsStore.load(prefs).themeMode) }
    var isSyncing by remember { mutableStateOf(false) }
    var lastSyncSummary by remember { mutableStateOf<String?>(null) }
    var showCrashLogs by remember { mutableStateOf(false) }
    var crashLogText by remember { mutableStateOf("") }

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
                        spotifyAccessToken = freshSettings.spotifyAccessToken,
                        spotifyRefreshToken = freshSettings.spotifyRefreshToken,
                        spotifyTokenObtainedAt = freshSettings.spotifyTokenObtainedAt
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
    if (showSpotifyConnect) {
        // Full-screen in-app sign-in (own layout, real height for the WebView).
        SpotifyConnectScreen(
            prefs = prefs,
            scope = scope,
            onUseBrowser = {
                showSpotifyConnect = false
                val effective = settings.spotifyClientId.ifBlank { SpotifyAuth.DEFAULT_CLIENT_ID }
                startSpotifyOAuth(context, effective, scope, snackbarHostState, prefs)
            },
            onResult = { success, message ->
                showSpotifyConnect = false
                // Pick up the freshly persisted token state.
                val fresh = SettingsStore.load(prefs)
                settings = settings.copy(
                    spotifyClientId = fresh.spotifyClientId,
                    spotifyAccessToken = fresh.spotifyAccessToken,
                    spotifyRefreshToken = fresh.spotifyRefreshToken,
                    spotifyTokenObtainedAt = fresh.spotifyTokenObtainedAt
                )
                val msg = when {
                    success -> "Spotify connected"
                    !message.isNullOrBlank() -> message
                    else -> null // cancel or browser fallback: stay quiet
                }
                if (msg != null) scope.launch { snackbarHostState.showSnackbar(msg) }
            }
        )
    } else {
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
            SectionHeader("Appearance")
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
                SecondaryColorRow(
                    selectedHex = settings.secondaryColorHex,
                    onSelect = { hex -> persist(settings.copy(secondaryColorHex = hex)) }
                )
            }
        }

        item {
            SectionHeader("Playback & queue")
        }
        item {
            SettingsCard {
                SettingStepperRow(
                    label = "Queue lookahead",
                    subtitle = "Tracks ranked ahead of the current one",
                    value = settings.queueLookahead,
                    min = 0,
                    max = 20
                ) { persist(settings.copy(queueLookahead = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Auto queue",
                    subtitle = "Keep the queue filled with fresh picks",
                    checked = settings.autoQueueEnabled
                ) { persist(settings.copy(autoQueueEnabled = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Max consecutive errors",
                    subtitle = "Give up after this many stream failures",
                    value = settings.maxConsecutiveErrors,
                    min = 0,
                    max = 8
                ) { persist(settings.copy(maxConsecutiveErrors = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Stream cache TTL",
                    subtitle = "Minutes to keep resolved stream URLs",
                    value = settings.streamCacheTtlMinutes,
                    min = 0,
                    max = 120
                ) { persist(settings.copy(streamCacheTtlMinutes = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Volume normalization",
                    subtitle = "ReplayGain-lite: normalize loudness to -14 LUFS",
                    checked = settings.normalizeVolume
                ) { persist(settings.copy(normalizeVolume = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingQualityRow(selected = settings.audioQuality) {
                    persist(settings.copy(audioQuality = it))
                }
            }
        }

        item {
            SectionHeader("Automation")
        }
        item {
            SettingsCard {
                // Off by default: enabling it opens a loopback HTTP port that a
                // local agent can drive with JSON, gated by the token below.
                SettingSwitchRow(
                    label = "Allow automation",
                    subtitle = if (settings.agentApiEnabled) {
                        "Agent control is listening on 127.0.0.1:8765"
                    } else {
                        "Off — a local agent can drive playback and the app"
                    },
                    checked = settings.agentApiEnabled
                ) { on ->
                    val settings2 = settings.copy(agentApiEnabled = on)
                    // Generate a token on first enable so the endpoint is never
                    // unauthenticated.
                    val withToken = if (on && settings2.agentApiToken.isBlank()) {
                        settings2.copy(agentApiToken = java.util.UUID.randomUUID().toString().take(32))
                    } else {
                        settings2
                    }
                    persist(withToken)
                    app.syncAgentServer()
                }
                }
                if (settings.agentApiEnabled) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    AutomationTokenRow(
                        token = settings.agentApiToken,
                        onCopy = { value ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Cadence agent token", value))
                            scope.launch { snackbarHostState.showSnackbar("Token copied") }
                        },
                        onRegenerate = {
                            persist(
                                settings.copy(
                                    agentApiToken = java.util.UUID.randomUUID().toString().take(32)
                                )
                            )
                            app.syncAgentServer()
                        }
                    )
                }
                item {
                    SettingsCard {
                        SettingSwitchRow(
                            label = "Use Blood resolver",
                            subtitle = if (settings.useBloodResolver) {
                                "Native decision core; Kotlin owns I/O; OFF by default on release builds"
                            } else {
                                "Standard Kotlin resolver; native core available on arm64 / API 28+ via toggle"
                            },
                            checked = settings.useBloodResolver
                        ) { on ->
                            persist(settings.copy(useBloodResolver = on))
                        }
                    }
                }
            }
        }

        item {
            SectionHeader("Recommendations")
        }
        item {
            SettingsCard {
                ListeningPreferencesCard(settings = settings) { new ->
                    persist(new)
                }
            }
        }

        item {
            SectionHeader("Lyrics")
        }
        item {
            SettingsCard {
                SettingSwitchRow(
                    label = "Lyrics",
                    subtitle = "Fetch lyric text from LRCLIB",
                    checked = settings.lyricsEnabled
                ) { persist(settings.copy(lyricsEnabled = it)) }
            }
        }

        item {
            SectionHeader("Account")
        }
        // Gated by feature flag below: hides the section from the UI while keeping
        // the code paths intact. Spotify's web API currently 403s without a
        // Premium app owner — see commit notes for details.
        val showSpotifyAccount = false
        if (showSpotifyAccount) {
        item {
            SettingsCard {
                var showAdvanced by remember { mutableStateOf(settings.spotifyClientId.isNotBlank()) }
                var clientId by remember { mutableStateOf(settings.spotifyClientId) }

                // ── Connect (no client id needed: the app ships a default) ──
                // Browser sign-in is the primary path: it works on low-memory / low-end
                // GPUs where an embedded WebView can't rasterize Spotify's page (Chromium
                // "tile memory limits exceeded" => blank). Same PKCE flow, one tap.
                TextButton(
                    onClick = {
                        val effective = settings.spotifyClientId.ifBlank { SpotifyAuth.DEFAULT_CLIENT_ID }
                        startSpotifyOAuth(context, effective, scope, snackbarHostState, prefs)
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
                // Optional: embedded in-app sign-in (no browser round trip). Best on
                // capable phones; on low-memory devices the page can render blank, so
                // it stays the secondary option.
                TextButton(
                    onClick = { showSpotifyConnect = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = "…or sign in in-app instead",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // ── Advanced: use your own Spotify app (collapsed by default) ──
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Advanced — use your own Spotify app",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        if (showAdvanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (showAdvanced) {
                    OutlinedTextField(
                        value = clientId,
                        onValueChange = {
                            clientId = it
                            // Persist immediately so the "Use browser instead" fallback
                            // (which reads the stored client id) picks up the override.
                            SettingsStore.save(prefs.edit(), settings.copy(spotifyClientId = it))
                        },
                        label = { Text("Spotify Client ID (optional override)") },
                        supportingText = {
                            Text(
                                text = "Leave blank to use the built-in app. Register " +
                                    "${SpotifyAuth.SPOTIFY_REDIRECT_URI} in your dashboard.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
                                val canSync = settings.spotifyAccessToken.isNotBlank() ||
                                    settings.spotifyRefreshToken.isNotBlank()
                                if (!canSync) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Connect Spotify first")
                                    }
                                    return@TextButton
                                }
                                isSyncing = true
                                lastSyncSummary = null
                                scope.launch(Dispatchers.IO) {
                                    val freshPrefs = context.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
                                    // Refreshes the access token via the stored PKCE refresh token when stale.
                                    val token = SpotifyAuth.ensureAccessToken(freshPrefs)
                                    if (token == null) {
                                        withContext(Dispatchers.Main) {
                                            isSyncing = false
                                            scope.launch { snackbarHostState.showSnackbar("Spotify sign-in expired — reconnect in Spotify") }
                                        }
                                        return@launch
                                    }
                                    val api = app.spotifyApi
                                    val repo = app.playlistRepository
                                    var totalTracks = 0
                                    var totalPlaylists = 0

                                    // Fetch all content first, so one batched genre lookup covers every track.
                                    val likedTracks = api.likedTracks(token)
                                    val playlistsWithTracks = api.playlists(token).map { pl ->
                                        pl to api.playlistTracks(token, pl.id)
                                    }
                                    val allArtistIds =
                                        (likedTracks + playlistsWithTracks.flatMap { it.second })
                                            .mapNotNull { it.artistId }.toSet()
                                    val artistGenres = allArtistIds.chunked(50).fold(emptyMap<String, String>()) { acc, ids ->
                                        acc + api.artistGenres(token, ids.toSet())
                                    }

                                    // Upsert Liked Songs (stable external id => re-sync updates, never duplicates).
                                    if (likedTracks.isNotEmpty()) {
                                        repo.upsertSpotify(
                                            name = "Liked Songs (Spotify)",
                                            externalId = "spotify:liked",
                                            tracks = likedTracks,
                                            coverUrl = likedTracks.firstOrNull()?.thumbnailUrl,
                                            artistGenres = artistGenres
                                        )
                                        totalTracks += likedTracks.size
                                        totalPlaylists++
                                    }

                                    // Upsert each user playlist by its Spotify id.
                                    for ((pl, tracks) in playlistsWithTracks) {
                                        if (tracks.isNotEmpty()) {
                                            repo.upsertSpotify(
                                                name = pl.name,
                                                externalId = "spotify:${pl.id}",
                                                tracks = tracks,
                                                coverUrl = pl.thumbnailUrl,
                                                artistGenres = artistGenres
                                            )
                                            totalTracks += tracks.size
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
                            enabled = !isSyncing && (
                                settings.spotifyAccessToken.isNotBlank() ||
                                    settings.spotifyRefreshToken.isNotBlank()
                            ),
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
        }

        item {
            SectionHeader("Updates")
        }
        item {
            SettingsCard {
                val state = UpdateChecker.state
                val lastChecked = if (state.lastCheckedAtMs > 0) {
                    java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.SHORT, java.text.DateFormat.SHORT
                    ).format(java.util.Date(state.lastCheckedAtMs))
                } else "Never"
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (state.checking) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                        OutlinedButton(
                            onClick = { UpdateChecker.checkNow(app) },
                            enabled = !state.checking
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Check for updates", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Last checked: $lastChecked",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.info != null && state.updateAvailable) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Update available: ${state.info!!.tagName} (${state.info!!.title})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (state.error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = state.error!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        item {
            SectionHeader("Diagnostics")
        }
        item {
            SettingsCard {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = "Crash logs are stored locally on this device and are never uploaded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = {
                            crashLogText = app.crashLog.read().ifBlank { "No crashes logged." }
                            showCrashLogs = true
                        }) {
                            Text("View crash logs")
                        }
                        TextButton(onClick = {
                            app.crashLog.clear()
                            scope.launch { snackbarHostState.showSnackbar("Crash logs cleared") }
                        }) {
                            Text("Clear crash logs")
                        }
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
    if (showCrashLogs) {
        AlertDialog(
            onDismissRequest = { showCrashLogs = false },
            title = { Text("Crash logs") },
            text = {
                Text(
                    text = crashLogText,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = { showCrashLogs = false }) { Text("Close") }
            }
        )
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

/**
 * Shows the agent-API token with a copy action and a regenerate button.
 * The token is a shared secret: an agent must send it as `X-Cadence-Token`.
 */
@Composable
private fun AutomationTokenRow(
    token: String,
    onCopy: (String) -> Unit,
    onRegenerate: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = "Access token",
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = token.ifBlank { "—" },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "Send it as the X-Cadence-Token header. Keep it private.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.size(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onCopy(token) },
                enabled = token.isNotBlank()
            ) { Text("Copy") }
            TextButton(onClick = onRegenerate) {
                Text("Regenerate")
            }
        }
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
 * Secondary colour picker: theme default plus [SECONDARY_COLOR_PRESETS].
 *
 * A selection is persisted as a "#RRGGBB" hex string through the existing persist()
 * path — [AppSettings.secondaryColorHex] null keeps the theme's own secondary colour.
 */
@Composable
private fun SecondaryColorRow(
    selectedHex: String?,
    onSelect: (String?) -> Unit
) {
    val swatches: List<Pair<String?, String>> =
        listOf(null to "Theme default") + SECONDARY_COLOR_PRESETS

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Text(
            text = "Secondary colour",
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = "Accent for buttons and highlights across the app",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        swatches.chunked(SECONDARY_COLORS_PER_ROW).forEach { rowSwatches ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowSwatches.forEach { (hex, name) ->
                    ColorSwatch(
                        color = if (hex == null) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            parseHexColor(hex) ?: MaterialTheme.colorScheme.secondary
                        },
                        selected = hex == selectedHex,
                        label = name,
                        onClick = { onSelect(hex) }
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Circular colour dot; [selected] adds a ring plus a contrast-safe check. */
@Composable
private fun ColorSwatch(
    color: Color,
    selected: Boolean,
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(COLOR_SWATCH_SIZE)
            .clip(CircleShape)
            .background(color)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                shape = CircleShape
            )
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = if (color.luminance() > 0.5f) Color.Black else Color.White,
                modifier = Modifier.size(18.dp)
            )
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
    // Persist pending state/verifier in prefs so MainActivity can verify on callback.
    val pending = SpotifyAuth.newPendingOAuth(prefs)
    val url = SpotifyAuth.buildAuthorizeUrl(clientId, pending)
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
