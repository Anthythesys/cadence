package com.cadence.app

import android.app.Application
import android.os.Environment
import com.cadence.app.config.SettingsStore
import com.cadence.app.data.DownloadRepository
import com.cadence.app.data.LikedSongsRepository
import com.cadence.app.data.LyricsRepository
import com.cadence.app.data.PlaylistRepository
import com.cadence.app.data.ThumbnailCache
import com.cadence.app.playback.ClientFailureStore
import com.cadence.app.playback.CredentialRefresher
import com.cadence.app.playback.QueueRepository
import com.cadence.app.playback.ResilientStreamResolver
import com.cadence.app.playback.StreamUrlCache
import com.cadence.app.recommend.AudioGenreClassifier
import com.cadence.app.recommend.DiscoveryRepository
import com.cadence.app.recommend.ListeningHistory
import com.cadence.app.recommend.RankerRunner
import com.cadence.app.source.SpotifyTrackResolver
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
import kotlinx.serialization.json.Json
import java.io.File

/** Application class exposing lazily-initialized core components. */
class CadenceApp : Application(), ImageLoaderFactory {

    companion object {
        @Volatile private var instance: CadenceApp? = null
        fun getInstance(ctx: android.content.Context): CadenceApp? = ctx.applicationContext as? CadenceApp
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Silent update check: throttled to one GitHub call every 6h, nothing on screen
        // until a newer release is actually found (see update/UpdateChecker).
        updateRepository
        UpdateChecker.checkOnStartup(this)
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
        ResilientStreamResolver(
            backend = backend,
            credentialRefresher = backend as CredentialRefresher,
            clientFailureStore = backend as ClientFailureStore,
            urlCache = cache
        ).also {
            // InnerTube expects a 16-char client playback nonce (cpn=), not a UUID.
            it.nonceGenerator = { generateClientPlaybackNonce() }
        }
    }
    val youtubeSearch: YouTubeSearch by lazy { YouTubeSearch() }
    val discoveryRepository: DiscoveryRepository by lazy { DiscoveryRepository(fileDir, youtubeSearch) }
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
    val spotifyResolver: SpotifyTrackResolver by lazy { SpotifyTrackResolver(youtubeSearch::search) }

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