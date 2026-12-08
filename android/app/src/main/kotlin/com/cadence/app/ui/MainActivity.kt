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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import com.cadence.app.ui.CadenceIcons
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.cadence.app.CadenceApp
import com.cadence.app.config.SettingsStore
import com.cadence.app.playback.PlaybackController
import com.cadence.app.ui.SpotifyAuth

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
                NavigationBarItem(selected = selectedTab == 4, onClick = { selectedTab = 4 }, icon = { Icon(Icons.Default.ShoppingCart, contentDescription = "Downloads") }, label = { Text("Downloads") })
                NavigationBarItem(selected = selectedTab == 5, onClick = { selectedTab = 5 }, icon = { Icon(Icons.Default.Done, contentDescription = "History") }, label = { Text("History") })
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
            when (selectedTab) {
                0 -> HomeScreen(app = app, controller = controller, refreshSignal = refreshSignal, onRefresh = { refreshSignal++ })
                1 -> LibraryScreen(app = app, controller = controller)
                2 -> SearchScreen(app = app, controller = controller)
                3 -> PlaylistsScreen(app = app, controller = controller)
                4 -> DownloadsScreen(app = app, controller = controller)
                5 -> HistoryScreen(app = app)
            }
        }
    }

    if (showPlayer) {
        PlayerScreen(app = app, controller = controller, onClose = { showPlayer = false })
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
private fun MiniPlayerRow(controller: PlaybackController, onOpenPlayer: () -> Unit) {
    Card(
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
                androidx.compose.material3.Surface(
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
                    IconButton(onClick = onOpenPlayer) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Open full player")
                    }
            }
        }
    }
}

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
