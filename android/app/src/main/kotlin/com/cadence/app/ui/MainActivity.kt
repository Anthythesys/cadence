package com.cadence.app.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.buildMediaItem
import com.cadence.app.ui.SpotifyAuth
import com.cadence.app.update.UpdateBanner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

private const val PREFERENCES_FILE = "com.cadence.app.prefs"

class MainActivity : ComponentActivity() {
    lateinit var spotifyPrefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        spotifyPrefs = getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
        handleSpotifyCallback(intent)
        val app = CadenceApp.getInstance(this)
        setContent {
            val prefs = getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
            
            // Observe settings changes in real-time
            var settings by remember { mutableStateOf(SettingsStore.load(prefs)) }
            
            DisposableEffect(Unit) {
                // Observe shared preferences for changes
                var observer: SharedPreferences.OnSharedPreferenceChangeListener? = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == "com.cadence.app.settings") {
                        settings = SettingsStore.load(prefs)
                    }
                }
                prefs.registerOnSharedPreferenceChangeListener(observer)
                onDispose {
                    prefs.unregisterOnSharedPreferenceChangeListener(observer)
                }
            }

            // When the user returns from the system "Install unknown apps" settings,
            // resume the update action that was gated on that permission.
            if (app != null) {
                DisposableEffect(app) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            com.cadence.app.update.UpdateChecker.onResume(app)
                            // Keep the agent endpoint in sync if the setting changed
                            // (or the process was restarted since it was toggled).
                            app.syncAgentServer()
                        }
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
            }

            CadenceTheme(themeMode = settings.themeMode) {
                // A picked secondary colour drives the whole accent family (primary,
                // secondary, tertiary + their containers and on-colors) so text/icons
                // tinted with any accent slot follow the pick; null keeps whatever
                // CadenceTheme built for the current theme mode.
                val themedColorScheme = withSecondaryColorOverride(
                    colorScheme = MaterialTheme.colorScheme,
                    hex = settings.secondaryColorHex
                )
                MaterialTheme(colorScheme = themedColorScheme) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        if (app == null) {
                            AppUnavailableScreen()
                        } else {
                            CadenceScaffold(
                                app = app,
                                themeMode = settings.themeMode,
                                secondaryColorHex = settings.secondaryColorHex,
                                onThemeModeChange = { settings = settings.copy(themeMode = it) },
                                preferredGenres = settings.preferredGenres,
                                preferredArtists = settings.preferredArtists
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSpotifyCallback(intent)
    }
}

// Toggles set in Settings → Appearance → Secondary colour are persisted to AppSettings.secondaryColorHex
private val HEX_COLOR = Regex("^#?[0-9a-fA-F]{6}$")

/**
 * Overlay a user-picked secondary colour (Settings → Appearance) onto [colorScheme].
 *
 * The whole accent family follows the pick, so every accent slot the UI tints with
 * recolors consistently: [ColorScheme.primary], [ColorScheme.secondary],
 * [ColorScheme.tertiary], their containers, and the matching on-colors — each derived
 * with plain lightness math. The containers are nudged darker in a dark scheme and
 * lighter in a light one, while each on-color is whichever of black/white reads better
 * against the slot it sits on. A null or malformed [hex] returns the scheme untouched,
 * i.e. the theme default.
 */
private fun withSecondaryColorOverride(colorScheme: ColorScheme, hex: String?): ColorScheme {
    val accent = parseHexColor(hex) ?: return colorScheme
    val dark = colorScheme.background.luminance() < 0.5f
    val containerStep = if (dark) ACCENT_LIGHTNESS_STEP_DARK else ACCENT_LIGHTNESS_STEP_LIGHT
    val primary = accent
    val secondary = accent
    val primaryContainer = shiftLightness(primary, containerStep)
    val secondaryContainer = shiftLightness(secondary, containerStep)
    return colorScheme.copy(
        primary = primary,
        primaryContainer = primaryContainer,
        onPrimary = readableOn(primary),
        onPrimaryContainer = readableOn(primaryContainer),
        secondary = secondary,
        secondaryContainer = secondaryContainer,
        onSecondary = readableOn(secondary)
    )
}

/** "#RRGGBB" (with or without "#") -> opaque [Color]; null for anything else. */
private fun parseHexColor(hex: String?): Color? {
    val raw = hex?.trim() ?: return null
    if (!HEX_COLOR.matches(raw)) return null
    return Color(0xFF000000L or raw.removePrefix("#").toLong(16))
}

/** Black or white, whichever contrasts better against [color]. */
private fun readableOn(color: Color): Color =
    if (color.luminance() > 0.45f) Color.Black else Color.White

/** Lightness nudges used for the accent-container variants. */
private const val ACCENT_LIGHTNESS_STEP_DARK = -0.14f
private const val ACCENT_LIGHTNESS_STEP_LIGHT = 0.16f

/** RGB (0..1 channels) -> HSL as [hue 0..360, saturation 0..1, lightness 0..1]. */
private fun rgbToHsl(r: Float, g: Float, b: Float, out: FloatArray) {
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2f
    if (max == min) {
        out[0] = 0f
        out[1] = 0f
        out[2] = l
        return
    }
    val d = max - min
    out[1] = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
    out[0] = when (max) {
        r -> (((g - b) / d + (if (g < b) 6f else 0f))) * 60f
        g -> ((b - r) / d + 2f) * 60f
        else -> ((r - g) / d + 4f) * 60f
    }
    out[2] = l
}

/** HSL (hue in degrees) back to an opaque [Color]. */
private fun hslToColor(hueDegrees: Float, saturation: Float, lightness: Float): Color {
    val h = (((hueDegrees % 360f) + 360f) % 360f) / 360f
    val q = if (lightness < 0.5f) {
        lightness * (1f + saturation)
    } else {
        lightness + saturation - lightness * saturation
    }
    val p = 2f * lightness - q
    return Color(
        red = hslChannel(h + 1f / 3f, p, q),
        green = hslChannel(h, p, q),
        blue = hslChannel(h - 1f / 3f, p, q)
    )
}

/** One HSL channel (see the classic hue-to-RGB helper). */
private fun hslChannel(t: Float, p: Float, q: Float): Float {
    var v = t
    if (v < 0f) v += 1f
    if (v > 1f) v -= 1f
    return when {
        v < 1f / 6f -> p + (q - p) * 6f * v
        v < 1f / 2f -> q
        v < 2f / 3f -> p + (q - p) * (2f / 3f - v) * 6f
        else -> p
    }
}

/** Nudge a colour's HSL lightness by [delta], keeping hue and saturation. */
private fun shiftLightness(color: Color, delta: Float): Color {
    val hsl = FloatArray(3)
    rgbToHsl(color.red, color.green, color.blue, hsl)
    return hslToColor(hsl[0], hsl[1], (hsl[2] + delta).coerceIn(0f, 1f))
}

/** Nav graph routes */
sealed class Route(val route: String) {
    object Home : Route("home")
    object Queue : Route("queue")
    object Search : Route("search")
    object Playlists : Route("playlists")
    object Player : Route("player")
    object Settings : Route("settings")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CadenceScaffold(
    app: CadenceApp,
    themeMode: String,
    secondaryColorHex: String?,
    onThemeModeChange: (String) -> Unit,
    preferredGenres: List<String>,
    preferredArtists: List<String>
) {
    val navController = rememberNavController()
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    // Song the player is previewing (opened from a queue cover) instead of playing.
    var playerPreview by remember { mutableStateOf<PlayerPreview?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val controller = remember { PlaybackController() }

    DisposableEffect(Unit) {
        controller.connect(context)
        com.cadence.app.agent.AgentRuntime.install(app, controller)
        // Let the agent open the player as a read-only preview of any song.
        com.cadence.app.agent.AgentRuntime.registerUi(
            com.cadence.app.agent.AgentRuntime.AgentUi(
                openPlayerPreview = { p -> playerPreview = p }
            )
        )
        onDispose {
            com.cadence.app.agent.AgentRuntime.install(app, controller)
            controller.disconnect()
        }
    }

    // Driven by HomeScreen's Recommended refresh button and the agent API.
    var refreshSignal by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cadence") },
                actions = {
                    IconButton(onClick = { com.cadence.app.update.UpdateChecker.checkNow(app) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Check for updates")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Open settings")
                    }
                }
            )
        },
        bottomBar = {
            BottomNavBar(navController = navController)
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Tab content
                Box(modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)) {
                    NavHost(navController, startDestination = Route.Home.route) {
                        composable(Route.Home.route) {
                            HomeScreen(
                                app = app,
                                controller = controller,
                                refreshSignal = refreshSignal,
                                onRefresh = { refreshSignal++ },
                                onOpenQueue = { navController.navigate(Route.Queue.route) },
                                preferredGenres = preferredGenres,
                                preferredArtists = preferredArtists
                            )
                        }
                        composable(Route.Queue.route) {
                            LibraryScreen(
                                app = app,
                                controller = controller,
                                preferredGenres = preferredGenres,
                                preferredArtists = preferredArtists,
                                onOpenPlayer = { showPlayer = true },
                                onPreviewSong = { song ->
                                    playerPreview = PlayerPreview(
                                        id = song.id,
                                        title = song.title,
                                        artist = song.artist,
                                        durationMs = if (song.durationMs > 0) song.durationMs.toLong() else null,
                                        source = "queue"
                                    )
                                }
                            )
                        }
                        composable(Route.Search.route) {
                            SearchScreen(
                                app = app,
                                controller = controller
                            )
                        }
                        composable(Route.Playlists.route) {
                            PlaylistsScreen(
                                app = app,
                                controller = controller,
                                preferredGenres = preferredGenres,
                                preferredArtists = preferredArtists
                            )
                        }
                    }
                }

                // Mini player at bottom (above navigation bar)
                if (controller.connected && controller.currentTitle != null) {
                    MiniPlayerRow(controller = controller, onOpenPlayer = { showPlayer = true })
                }

                // In-app update banner (GitHub releases); renders itself only when a
                // newer release is available. The silent 6h-throttled check runs from
                // CadenceApp.onCreate.
                UpdateBanner(
                    app = app,
                    modifier = Modifier.fillMaxWidth().padding(8.dp)
                )
            }
        }
    }

    if (showPlayer || playerPreview != null) {
        PlayerScreen(
            app = app,
            controller = controller,
            onClose = {
                showPlayer = false
                playerPreview = null
            },
            onOpenQueue = {
                showPlayer = false
                playerPreview = null
                navController.navigate(Route.Queue.route)
            },
            preview = playerPreview,
            onPlayPreview = { p ->
                playerPreview = null
                controller.controller?.let { ctrl ->
                    val item = buildMediaItem(p.id, p.title, p.artist, null)
                    ctrl.setMediaItems(listOf(item))
                    ctrl.prepare()
                    ctrl.play()
                }
            }
        )
    }

    if (showSettings) {
        SettingsScreen(
            app = app,
            snackbarHostState = snackbarHostState,
            onThemeModeChange = onThemeModeChange,
            onClose = { showSettings = false }
        )
    }
}

@Composable
private fun BottomNavBar(navController: NavController) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: Route.Home.route

    val items = listOf(
        Route.Home to Icons.Default.Home,
        Route.Queue to Icons.Default.List,
        Route.Search to Icons.Default.Search,
        Route.Playlists to Icons.Default.Star
    )

    NavigationBar(modifier = Modifier.fillMaxWidth()) {
        items.forEach { (route, icon) ->
            val selected = currentRoute == route.route
            NavigationBarItem(
                selected = selected,
                onClick = {
                    if (!selected) {
                        navController.navigate(route.route)
                    }
                },
                icon = { Icon(icon, contentDescription = route.route.capitalize()) },
                label = { Text(route.route.capitalize()) }
            )
        }
    }
}

/** Handle the cadence://spotify-callback deep link from the Spotify PKCE login. */
private fun MainActivity.handleSpotifyCallback(intent: Intent?) {
    val data = intent?.data ?: return
    if (data.scheme != "cadence" || data.host != "spotify-callback") return
    val code = data.getQueryParameter("code")
    val state = data.getQueryParameter("state")
    val storedState = spotifyPrefs.getString("spotify_oauth_state", null)
    val verifier = spotifyPrefs.getString("spotify_oauth_verifier", null)
    // Clear the one-time state/verifier immediately to prevent double-handling
    spotifyPrefs.edit().remove("spotify_oauth_state").remove("spotify_oauth_verifier").apply()
    if (code == null || state == null || storedState == null || verifier == null || state != storedState) {
        // If already cleared (double callback), fail silently rather than showing error toast
        return
    }
    // Guard against processing the same authorization code twice
    val lastHandledCode = spotifyPrefs.getString("spotify_last_handled_code", null)
    if (lastHandledCode != null && lastHandledCode == code) {
        return
    }
    spotifyPrefs.edit().putString("spotify_last_handled_code", code).apply()
    exchangeSpotifyCode(code, verifier)
}

private fun MainActivity.exchangeSpotifyCode(code: String, verifier: String) {
    val clientId = SettingsStore.load(spotifyPrefs).spotifyClientId
    if (clientId.isBlank()) {
        Toast.makeText(this, "Enter a Spotify Client ID first", Toast.LENGTH_SHORT).show()
        return
    }
    // Network on a background thread — never block the main thread in onCreate.
    Thread {
        try {
            val body = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", SpotifyAuth.SPOTIFY_REDIRECT_URI)
                .add("client_id", clientId)
                .add("code_verifier", verifier)
                .build()
            val request = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(body)
                .build()
            OkHttpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    runOnUiThread { Toast.makeText(this, "Spotify sign-in failed (${response.code})", Toast.LENGTH_SHORT).show() }
                    return@use
                }
                val text = response.body?.string().orEmpty()
                val token = Json { ignoreUnknownKeys = true }.decodeFromString<SpotifyTokenResponse>(text).access_token
                val settings = SettingsStore.load(spotifyPrefs).copy(spotifyAccessToken = token)
                spotifyPrefs.edit().also { SettingsStore.save(it, settings) }.apply()
                runOnUiThread { Toast.makeText(this, "Spotify connected", Toast.LENGTH_SHORT).show() }
            }
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "Spotify sign-in error: ${e.message}", Toast.LENGTH_SHORT).show() }
        }
    }.start()
}

@kotlinx.serialization.Serializable
private data class SpotifyTokenResponse(val access_token: String)

@Composable
private fun AppUnavailableScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = "Cadence could not start", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "The application components are unavailable in this build. " +
                    "Make sure the app is running with a CadenceApp application class.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}