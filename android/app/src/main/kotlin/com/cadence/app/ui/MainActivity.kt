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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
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
            var themeMode by rememberSaveable { mutableStateOf(SettingsStore.load(prefs).themeMode) }
            // Settings writes themeMode straight to prefs; pick the value up on
            // ON_RESUME (the Settings screen is a full-screen overlay) so a change
            // repaints the whole app immediately, same as the theme-mode callback.
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        val current = SettingsStore.load(prefs)
                        themeMode = current.themeMode
                    }
                }
                this@MainActivity.lifecycle.addObserver(observer)
                onDispose { this@MainActivity.lifecycle.removeObserver(observer) }
            }
            CadenceTheme(themeMode = themeMode) {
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSpotifyCallback(intent)
    }
}

/** ###RRGGBB / #RRGGBB string accepted by the secondary colour picker. */
private val HEX_COLOR = Regex("^#?[0-9a-fA-F]{6}$")

/** "#RRGGBB" (with or without "#") -> opaque [Color]; null for anything else. */
private fun parseHexColor(hex: String?): Color? {
    val raw = hex?.trim() ?: return null
    if (!HEX_COLOR.matches(raw)) return null
    return Color(0xFF000000L or raw.removePrefix("#").toLong(16))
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
    onThemeModeChange: (String) -> Unit
) {
    val navController = rememberNavController()
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val controller = remember { PlaybackController() }

    DisposableEffect(Unit) {
        controller.connect(context)
        onDispose { controller.disconnect() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cadence") },
                actions = {
                    IconButton(onClick = {
                        // Pop to home and trigger refresh
                        navController.popBackStack(Route.Home.route, inclusive = false)
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh recommendations")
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
                                refreshSignal = 0,
                                onRefresh = {},
                                onOpenQueue = { navController.navigate(Route.Queue.route) }
                            )
                        }
                        composable(Route.Queue.route) {
                            LibraryScreen(
                                app = app,
                                controller = controller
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
                                controller = controller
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

    if (showPlayer) {
        PlayerScreen(
            app = app,
            controller = controller,
            onClose = { showPlayer = false },
            onOpenQueue = { showPlayer = false; navController.navigate(Route.Queue.route) }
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
        Route.Playlists to Icons.Default.List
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