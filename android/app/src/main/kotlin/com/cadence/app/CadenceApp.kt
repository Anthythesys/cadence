package com.cadence.app

import android.app.Application
import android.os.Environment
import com.cadence.app.agent.AgentHttpServer
import com.cadence.app.agent.AgentRuntime
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import com.cadence.app.data.CrashLogRepository
import com.cadence.app.data.DislikedSongsRepository
import com.cadence.app.data.DownloadRepository
import com.cadence.app.data.HiddenSongsRepository
import com.cadence.app.data.LikedSongsRepository
import com.cadence.app.data.SuppressedTracksRepository
import com.cadence.app.data.LyricsRepository
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.SearchHistoryRepository
import com.cadence.app.data.ThumbnailCache
import com.cadence.app.playback.ClientFailureStore
import com.cadence.app.playback.CrashHandler
import com.cadence.app.playback.CredentialRefresher
import com.cadence.app.playback.BloodResolverBridge
import com.cadence.app.playback.BloodResolverSupport
import com.cadence.app.playback.QueueRepository
import com.cadence.app.playback.ResilientStreamResolver
import com.cadence.app.playback.StreamUrlCache
import com.cadence.app.recommend.AudioGenreClassifier
import com.cadence.app.recommend.DiscoveryRepository
import com.cadence.app.recommend.ListeningHistory
import com.cadence.app.recommend.RankerRunner
import com.cadence.app.source.SearchCache
import com.cadence.app.source.SpotifyTrackResolver
import com.cadence.app.source.iTunesSearch
import com.cadence.app.source.YouTubeMusicBackend
import com.cadence.app.source.YouTubeSearch
import com.cadence.app.source.genre.GenreCatalog
import com.cadence.app.source.genre.GenreGuess
import com.cadence.app.source.genre.GenreResolver
import com.cadence.app.source.genre.ITunesGenreSource
import com.cadence.app.source.spotify.SpotifyApi
import com.cadence.app.update.UpdateChecker
import com.cadence.app.update.UpdateRepository
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

/** Application class exposing lazily-initialized core components. */
class CadenceApp : Application(), ImageLoaderFactory {

    companion object {
        @Volatile private var instance: CadenceApp? = null
        fun getInstance(ctx: android.content.Context): CadenceApp? = ctx.applicationContext as? CadenceApp

        /** Skip background backfill once the local genre catalog has this many entries. */
        const val GENRE_CATALOG_BACKFILL_MIN_ENTRIES = 10
        /** Recent history + playlist songs handed to one rate-limited backfill pass. */
        const val GENRE_BACKFILL_ITEM_LIMIT = 30
    }

    /** Background-only scope for best-effort startup metadata work. */
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Install crash logging first so any startup failure is captured locally.
        CrashHandler.install(crashLog)
        // Silent update check: throttled to one GitHub call every 6h, nothing on screen
        // until a newer release is actually found (see update/UpdateChecker).
        updateRepository
        UpdateChecker.checkOnStartup(this)
        startGenreCatalogBackfill()
        syncAgentServer()
    }

    /**
     * Starts or stops the agent HTTP endpoint to match the user's setting.
     *
     * The server is OFF unless the user explicitly enables it (Settings →
     * Automation), and it always requires the shared token. Loopback is not
     * isolated between apps, so an always-on unauthenticated endpoint would let
     * any installed app drive playback and the updater — and it is the pattern
     * app scanners flag as potentially harmful.
     */
    fun syncAgentServer() {
        val settings = runCatching {
            SettingsStore.load(getSharedPreferences("com.cadence.app.prefs", MODE_PRIVATE))
        }.getOrNull() ?: AppSettings()
        val shouldRun = settings.agentApiEnabled && settings.agentApiToken.isNotBlank()
        if (shouldRun) {
            if (agentServer?.isRunning() != true) {
                agentServer?.stop()
                agentServer = AgentHttpServer(token = settings.agentApiToken) {
                    AgentRuntime.handle(it)
                }.also { it.start() }
            }
        } else {
            agentServer?.stop()
            agentServer = null
        }
    }

    /** True while the agent endpoint is listening. */
    fun isAgentServerRunning(): Boolean = agentServer?.isRunning() == true

    private var agentServer: AgentHttpServer? = null

    override fun onTerminate() {
        agentServer?.stop()
        super.onTerminate()
    }

    /**
     * Seed the genre catalogue from recent history + playlist songs on a background
     * thread. Only runs when the catalog is still sparse; [GenreResolver.backfill]
     * rate-limits its own iTunes lookups. Best-effort: failures are swallowed and
     * neither startup nor playback ever waits for this job.
     */
    private fun startGenreCatalogBackfill() {
        startupScope.launch {
            runCatching {
                if (genreCatalog.entries().size >= GENRE_CATALOG_BACKFILL_MIN_ENTRIES) return@runCatching
                val recent = runCatching { history.recentEntries(20) }.getOrDefault(emptyList())
                    .map { (it.title.orEmpty()) to (it.artist.orEmpty()) }
                val playlistSongs = runCatching { playlistRepository.load() }
                    .getOrDefault(emptyList())
                    .flatMap { it.songs }
                    .map { it.title to it.artist }
                val items = (recent + playlistSongs)
                    .filter { (title, artist) -> title.isNotBlank() && artist.isNotBlank() }
                    .distinct()
                    .take(GENRE_BACKFILL_ITEM_LIMIT)
                if (items.isNotEmpty()) genreResolver.backfill(items, maxPerMinute = 20)
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(100L * 1024 * 1024)
                    .build()
            }
            .build()
    }

    private val json by lazy { Json { ignoreUnknownKeys = true } }
    // Do NOT touch filesDir here: Android attaches the base context only after
    // the Application constructor has run (see onCreate above).
    private val fileDir by lazy { filesDir }
    private val historyFile by lazy { File(fileDir, "listening_history.json") }
    private val cache by lazy {
        StreamUrlCache(
            ttlMinutes = SettingsStore.load(
                getSharedPreferences("com.cadence.app.prefs", android.content.Context.MODE_PRIVATE)
            ).streamCacheTtlMinutes.toLong()
        )
    }
    // Lazy: applicationContext is only available AFTER Application.attachBaseContext runs,
    // which happens after the constructor. The context enables the WebView PoToken
    // provider (WEB_BOTGUARD); without it the extractor has no tokens at all.
    private val backend by lazy { YouTubeMusicBackend(applicationContext) }
    // Spotify API client for reading liked tracks and playlists
    private val spotifyClient by lazy { SpotifyApi() }

    // --- Singletons, lazily initialised once at startup ---
    val settingsStore: SettingsStore by lazy { SettingsStore }
    val queueRepository: QueueRepository by lazy { QueueRepository(fileDir, json) }
    val history: ListeningHistory by lazy { ListeningHistory(historyFile, json) }
    val resolver: ResilientStreamResolver by lazy {
        // Experimental native (Blood) policy. Release: OFF unless the user opts in
        // via settings. Debug: ON by default so the native core is exercised on
        // test builds (arm64/API 28+), guarded by availability.
        val isDebug = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val useNative = runCatching {
            val settings = SettingsStore.load(
                getSharedPreferences("com.cadence.app.prefs", android.content.Context.MODE_PRIVATE)
            )
            val available = BloodResolverSupport.isAvailable()
            android.util.Log.i("BloodResolver", "decision: useBloodResolver=${settings.useBloodResolver} isDebug=$isDebug available=$available")
            (settings.useBloodResolver || isDebug) && available
        }.getOrDefault(false)
        ResilientStreamResolver(
            backend = backend,
            credentialRefresher = backend as CredentialRefresher,
            clientFailureStore = backend as ClientFailureStore,
            urlCache = cache,
            nativeDelegate = if (useNative) {
                BloodResolverBridge(
                    backend = backend,
                    credentialRefresher = backend as CredentialRefresher,
                    clientFailureStore = backend as ClientFailureStore,
                    cacheTtlMs = cache.ttlMillis,
                    negativeTtlMs = 60_000L
                )
            } else null
        ).also {
            // InnerTube expects a 16-char client playback nonce (cpn=), not a UUID.
            it.nonceGenerator = { generateClientPlaybackNonce() }
        }
    }
    val youtubeSearch: YouTubeSearch by lazy {
        YouTubeSearch(cache = SearchCache(File(fileDir, "search_cache.json")))
    }
    val iTunesSearch: iTunesSearch by lazy {
        iTunesSearch(cache = SearchCache(File(fileDir, "itunes_search_cache.json")))
    }
    val discoveryRepository: DiscoveryRepository by lazy {
        DiscoveryRepository(
            filesDir = fileDir,
            search = youtubeSearch,
            iTunesSearch = iTunesSearch,
            // Artist-sourced hits can inherit a known local genre; genre-sourced
            // hits are tagged with their query genre by the repository itself.
            genreLookup = { title: String, artist: String ->
                runCatching { genreCatalog.get(title, artist)?.genre }.getOrNull()
            }
        )
    }
    val playlistRepository: PlaylistRepository by lazy {
        val dir = File(fileDir, "playlists").apply { mkdirs() }
        PlaylistRepository(dir, json)
    }
    val downloadRepository: DownloadRepository by lazy {
        val indexDir = File(fileDir, "downloads").apply { mkdirs() }
        // App-private external music storage, falling back to internal files if unavailable.
        val musicDir = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(fileDir, "music").apply { mkdirs() }
        DownloadRepository(filesDir = musicDir, indexDir = indexDir, json = json)
    }
    val lyricsRepository: LyricsRepository by lazy { LyricsRepository() }
    val likedSongs: LikedSongsRepository by lazy { LikedSongsRepository(File(fileDir, "liked_songs.json"), json) }
    val hiddenSongs: HiddenSongsRepository by lazy { HiddenSongsRepository(File(fileDir, "hidden_songs.json"), json) }
    val suppressedTracks: SuppressedTracksRepository by lazy { SuppressedTracksRepository(File(fileDir, "suppressed_tracks.json"), json) }
    val dislikedSongs: DislikedSongsRepository by lazy { DislikedSongsRepository(File(fileDir, "disliked_songs.json"), json) }
    val searchHistory: SearchHistoryRepository by lazy { SearchHistoryRepository(File(fileDir, "search_history.json"), json) }
    /** Dependency-free, local-only crash log surfaced in Settings → Diagnostics. */
    val crashLog: CrashLogRepository by lazy { CrashLogRepository(File(fileDir, "crash_log.txt")) }
    val thumbnailCache: ThumbnailCache by lazy { ThumbnailCache(File(fileDir, "thumbnail_cache.json"), json) }
    val rankerRunner: RankerRunner by lazy {
        // NOTE: model may not exist in debug builds; wrap in try/catch
        try {
            RankerRunner.fromAssets(this, "ranker.onnx")
        } catch (e: Exception) {
            throw IllegalStateException("ranker.onnx not found in assets — cannot start without model", e)
        }
    }
    val spotifyApi: SpotifyApi by lazy { spotifyClient }
    // In-app updates: polls the public GitHub releases API, no auth, degrades silently.
    val updateRepository: UpdateRepository by lazy { UpdateRepository(applicationContext) }
    val spotifyResolver: SpotifyTrackResolver by lazy {
        SpotifyTrackResolver(
            search = youtubeSearch::search,
            cacheFile = File(fileDir, "spotify_video_cache.json")
        )
    }

    // --- Genre metadata (iTunes + local catalog + manual overrides) ---
    val iTunesGenreSource: ITunesGenreSource by lazy { ITunesGenreSource() }
    val genreCatalog: GenreCatalog by lazy { GenreCatalog(File(fileDir, "genre_catalog.json"), json) }
    // On-device ONNX audio classifier; best-effort (null when assets/model unavailable).
    val audioGenreClassifier: AudioGenreClassifier? by lazy {
        try {
            AudioGenreClassifier.fromAssets(this)
        } catch (e: Exception) {
            null
        }
    }
    val genreResolver: GenreResolver by lazy {
        GenreResolver.get(this).also { resolver ->
            // Suspend hook: runs on Dispatchers.IO after iTunes lookup fails.
            resolver.setAudioClassifierHook { _, _, file ->
                file?.let { f ->
                    audioGenreClassifier?.classify(f)?.let { (g, c) ->
                        GenreGuess(g, "audio", c)
                    }
                }
            }
        }
    }
}