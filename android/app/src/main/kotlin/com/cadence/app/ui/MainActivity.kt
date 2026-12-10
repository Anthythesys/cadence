package com.cadence.app.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.widget.Toast
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import com.cadence.app.ui.CadenceIcons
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import com.cadence.app.config.SettingsStore
import com.cadence.app.playback.PlaybackController
import com.cadence.app.ui.SpotifyAuth
import com.cadence.app.update.UpdateBanner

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
            var themeMode by rememberSaveable { mutableStateOf(SettingsStore.load(prefs).themeMode) }
            var secondaryColorHex by rememberSaveable { mutableStateOf(SettingsStore.load(prefs).secondaryColorHex) }
            // Settings writes both preferences straight to prefs; pick the values up on
            // ON_RESUME (the Settings screen is a full-screen overlay) so a change
            // repaints the whole app immediately, same as the theme-mode callback.
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        val current = SettingsStore.load(prefs)
                        themeMode = current.themeMode
                        secondaryColorHex = current.secondaryColorHex
                    }
                }
                this@MainActivity.lifecycle.addObserver(observer)
                onDispose { this@MainActivity.lifecycle.removeObserver(observer) }
            }
            CadenceTheme(themeMode = themeMode) {
                // A picked secondary colour drives the whole accent family (primary,
                // secondary, tertiary + their containers and on-colors) so text/icons
                // tinted with any accent slot follow the pick; null keeps whatever
                // CadenceTheme built for the current theme mode.
                val themedColorScheme = withSecondaryColorOverride(
                    colorScheme = MaterialTheme.colorScheme,
                    hex = secondaryColorHex
                )
                MaterialTheme(colorScheme = themedColorScheme) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        if (app == null) {
                            AppUnavailableScreen()
                        } else {
                            CadenceScaffold(
                                app = app,
                                themeMode = themeMode,
                                onThemeModeChange = { themeMode = it }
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

/** ###RRGGBB / #RRGGBB string accepted by the secondary colour picker. */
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
    val tertiary = accent
    val primaryContainer = shiftLightness(primary, containerStep)
    val secondaryContainer = shiftLightness(secondary, containerStep)
    val tertiaryContainer = shiftLightness(tertiary, containerStep)
    return colorScheme.copy(
        primary = primary,
        primaryContainer = primaryContainer,
        onPrimary = readableOn(primary),
        onPrimaryContainer = readableOn(primaryContainer),
        secondary = secondary,
        secondaryContainer = secondaryContainer,
        onSecondary = readableOn(secondary),
        onSecondaryContainer = readableOn(secondaryContainer),
        tertiary = tertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiary = readableOn(tertiary),
        onTertiaryContainer = readableOn(tertiaryContainer)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CadenceScaffold(
    app: CadenceApp,
    themeMode: String,
    onThemeModeChange: (String) -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var refreshSignal by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val controller = remember { PlaybackController() }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(Unit) {
        controller.connect(context)
        onDispose { controller.disconnect() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cadence") },
                actions = {
                    IconButton(onClick = { refreshSignal++; selectedTab = 0 }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh recommendations")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Open settings")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(modifier = Modifier.fillMaxWidth()) {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Default.Home, contentDescription = "Home") }, label = { Text("Home") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Default.List, contentDescription = "Queue") }, label = { Text("Queue") })
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Default.Search, contentDescription = "Search") }, label = { Text("Search") })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Default.List, contentDescription = "Playlists") }, label = { Text("Playlists") })
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            // On a short landscape screen the search field + type filters already
            // fill the viewport; hide the mini-player on that tab so results can
            // still be shown (playback stays available from the other tabs).
            val screenHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
            val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
            val compactSearch = selectedTab == 2 && screenWidth > screenHeight
            if (controller.connected && controller.currentTitle != null && !compactSearch) {
                MiniPlayerRow(controller = controller, onOpenPlayer = { showPlayer = true })
            }
            // Tab content fills the area; the update banner overlays its bottom so
            // it never steals layout space (a sibling after a fillMaxSize screen
            // would be laid out off-screen).
            Box(modifier = Modifier.fillMaxSize()) {
                when (selectedTab) {
                    0 -> HomeScreen(app = app, controller = controller, refreshSignal = refreshSignal, onRefresh = { refreshSignal++ })
                    1 -> LibraryScreen(app = app, controller = controller)
                    2 -> SearchScreen(app = app, controller = controller)
                    else -> PlaylistsScreen(app = app, controller = controller)
                }
                // In-app update banner (GitHub releases); renders itself only when a
                // newer release is available. The silent 6h-throttled check runs from
                // CadenceApp.onCreate.
                UpdateBanner(
                    app = app,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp)
                )
            }
        }
    }

    if (showPlayer) {
        // Queue tab index: Home=0, Queue=1, Search=2, Playlists=3.
        PlayerScreen(
            app = app,
            controller = controller,
            onClose = { showPlayer = false },
            onOpenQueue = { showPlayer = false; selectedTab = 1 }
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
