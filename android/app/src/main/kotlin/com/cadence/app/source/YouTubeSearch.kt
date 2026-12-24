package com.cadence.app.source

import android.util.Log
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A single YouTube Music search result.
 *
 * @param id           11-character YouTube video id, as consumed by [com.cadence.app.playback.StreamBackend.resolve].
 *                      For playlists, this is the playlist browseId (e.g., "PL...", "UU...", "OL...", or a long browseId).
 * @param title        Track title or playlist name.
 * @param artist       Best-effort artist name (album / suffix runs are stripped) or playlist owner.
 * @param thumbnailUrl Best-effort thumbnail URL (largest rendition) or null when absent.
 * @param type         Result type: "Song", "Video", "Playlist", or "Album".
 * @param durationMs   Duration in milliseconds, 0 when unknown / not provided by the backend.
 */
@kotlinx.serialization.Serializable
data class SearchHit(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val type: String = "Song",
    val durationMs: Int = 0
)

/**
 * Search repository over `InnerTube.search` for the YouTube Music web client.
 *
 * The innertubex `SearchResponse` model is raw `JsonObject`-based (there is no
 * typed song model), so the traversal lives here as the pure functions
 * [parseSearchResponse] and [parseSearchText]: they never touch the network and
 * never throw, which keeps them unit-testable.
 */
class YouTubeSearch(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val innerTube: InnerTube = InnerTube(httpClient),
    /** Optional query cache; CadenceApp injects a file in its private dir. */
    private val cache: SearchCache? = null,
    /** Global cap on simultaneous YouTube Music searches (avoids rate limiting). */
    private val maxConcurrent: Int = 2,
    private val retryDelayMs: Long = 1_000L
) {

    private val semaphore = Semaphore(maxConcurrent)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<List<SearchHit>>>()

    /**
     * Search YouTube Music.
     *
     * Applies, in order: a fresh query cache, in-flight coalescing (so the three
     * parallel discovery calls never repeat the same query), a concurrency cap,
     * and one retry with a 1s delay. Returns an empty list on persistent failure;
     * only coroutine cancellation is rethrown.
     */
    suspend fun search(query: String): List<SearchHit> {
        val key = query.trim().lowercase()
        if (key.isBlank()) return emptyList()

        cache?.get(key)?.let { return it }

        val existing = inFlight[key]
        if (existing != null) return existing.await()

        val deferred = CompletableDeferred<List<SearchHit>>()
        if (inFlight.putIfAbsent(key, deferred) != null) return inFlight[key]!!.await()
        try {
            val hits = fetchWithRetry(query)
            cache?.put(key, hits)
            // Complete before removing from inFlight so a caller that arrives in
            // between reads a completed deferred rather than starting a new search.
            deferred.complete(hits)
            return hits
        } catch (e: CancellationException) {
            deferred.complete(emptyList())
            throw e
        } catch (e: Throwable) {
            val hits = emptyList<SearchHit>()
            cache?.put(key, hits)
            deferred.complete(hits)
            return hits
        } finally {
            inFlight.remove(key, deferred)
        }
    }

    private suspend fun fetchWithRetry(query: String): List<SearchHit> =
        withContext(Dispatchers.IO) {
            repeat(2) { attempt ->
                try {
                    return@withContext semaphore.withPermit {
                        val response: HttpResponse =
                            innerTube.search(
                                client = YouTubeClient.WEB_REMIX,
                                query = query,
                                // Anonymous search: never attach account cookies.
                                setLogin = false
                            )
                        parseSearchText(response.bodyAsText())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Search attempt ${attempt + 1} failed for \"$query\": ${e.message}")
                    if (attempt == 0) delay(retryDelayMs)
                }
            }
            emptyList()
        }

    /**
     * Browse a YouTube Music playlist and return its tracks.
     *
     * Uses the anonymous WEB_REMIX client, so no account cookies are attached.
     * Returns an empty list on *any* transport or parse failure; only coroutine
     * cancellation is rethrown.
     */
    suspend fun browsePlaylist(playlistId: String): List<SearchHit> {
        if (playlistId.isBlank()) return emptyList()
        return withContext(Dispatchers.IO) {
            try {
                val response: HttpResponse =
                    innerTube.browse(
                        client = YouTubeClient.WEB_REMIX,
                        browseId = playlistId,
                        setLogin = false
                    )
                parsePlaylistResponse(response.bodyAsText())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }
        }
    }

    /** Releases library-owned coroutine work, and the [HttpClient] when we own it. */
    fun close() {
        runCatching { innerTube.close() }
        runCatching { httpClient.close() }
    }

    companion object {

        /** Lenient parser: InnerTube payloads carry far more keys than we read. */
        internal val json: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        internal fun defaultHttpClient(): HttpClient =
            HttpClient(OkHttp) {
                followRedirects = true
                // InnerTube.search posts a typed SearchBody; without this plugin
                // Ktor cannot serialize it ("Fail to prepare request body").
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; isLenient = true }) }
                install(HttpTimeout) {
                    requestTimeoutMillis = 30_000L
                    connectTimeoutMillis = 15_000L
                    socketTimeoutMillis = 30_000L
                }
            }

        /**
         * Parse an InnerTube search payload from raw JSON text.
         * Never throws: malformed input yields an empty list.
         */
        internal fun parseSearchText(text: String): List<SearchHit> =
            try {
                when (val root = json.parseToJsonElement(text)) {
                    is JsonObject -> parseSearchResponse(root)
                    else -> emptyList()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }

        /**
         * Parse an InnerTube playlist-browse payload from raw JSON text.
         *
         * The payload holds the playlist tracks as `musicResponsiveListItemRenderer`
         * nodes, usually inside a `musicPlaylistShelfRenderer`. The shelf is scanned
         * first; a generic recursive scan is the fallback for layouts we have not seen.
         *
         * Never throws: malformed input yields an empty list.
         */
        internal fun parsePlaylistResponse(text: String): List<SearchHit> =
            try {
                val root = json.parseToJsonElement(text) as? JsonObject ?: return emptyList()
                val renderers = ArrayList<JsonObject>()
                val shelf = findPlaylistShelf(root)
                if (shelf != null) collectItemRenderers(shelf, renderers, depth = 0)
                if (renderers.isEmpty()) collectItemRenderers(root, renderers, depth = 0)
                dedupe(renderers)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }

        /** Depth-bounded search for a `musicPlaylistShelfRenderer` node. */
        private fun findPlaylistShelf(node: JsonElement, depth: Int = 0): JsonObject? {
            if (depth > MAX_DEPTH) return null
            when (node) {
                is JsonObject -> {
                    (node["musicPlaylistShelfRenderer"] as? JsonObject)?.let { return it }
                    for ((_, value) in node) {
                        findPlaylistShelf(value, depth + 1)?.let { return it }
                    }
                }

                is JsonArray -> for (item in node) {
                    findPlaylistShelf(item, depth + 1)?.let { return it }
                }

                else -> Unit
            }
            return null
        }

        /**
         * Extract songs from an already-parsed search response.
         *
         * Handles the WEB_REMIX shapes seen in the wild:
         * - `contents.tabbedSearchResultsRenderer.tabs[].tabContent.tabRenderer.content.sectionListRenderer`
         * - `contents.sectionListRenderer`
         * - `continuationContents.musicShelfContinuation`
         *
         * Never throws; unrecognised structures yield an empty list.
         */
        internal fun parseSearchResponse(root: JsonObject?): List<SearchHit> {
            if (root == null) return emptyList()
            val renderers = ArrayList<JsonObject>()

            val contents = root["contents"] as? JsonObject
            if (contents != null) {
                val tabs = (contents["tabbedSearchResultsRenderer"] as? JsonObject)
                    ?.get("tabs") as? JsonArray
                if (tabs != null) {
                    for (tab in tabs) {
                        val tabContent = (tab as? JsonObject)?.get("tabContent") as? JsonObject
                        val tabRenderer = tabContent?.get("tabRenderer") as? JsonObject
                        collectSections(tabRenderer?.get("content") as? JsonObject ?: tabContent, renderers)
                    }
                }
                // Plain (non-tabbed) layout.
                collectSections(contents, renderers)
            }

            collectSections((root["continuationContents"] as? JsonObject), renderers)

            // Last resort: the nesting differs from every known layout.
            if (renderers.isEmpty()) collectItemRenderers(root, renderers, depth = 0)

            return dedupe(renderers)
        }

        /** Resolve a node that may hold a `sectionListRenderer` (or rows directly). */
        private fun collectSections(node: JsonObject?, out: MutableList<JsonObject>) {
            if (node == null) return
            val sectionList = node["sectionListRenderer"] as? JsonObject
            val sections = (sectionList?.get("contents") as? JsonArray) ?: (node["contents"] as? JsonArray)
            for (section in sections.orEmpty()) {
                val obj = section as? JsonObject ?: continue
                // A section is normally a shelf that wraps the actual rows.
                for (key in SHELF_KEYS) {
                    val shelf = obj[key] as? JsonObject ?: continue
                    addItems(shelf["contents"] as? JsonArray, out)
                }
                // Rows may also sit directly under the section.
                addItems(JsonArray(listOf(obj)), out, directRendererOnly = true)
            }
        }

        private fun addItems(
            items: JsonArray?,
            out: MutableList<JsonObject>,
            directRendererOnly: Boolean = false
        ) {
            if (items == null) return
            for (item in items) {
                val obj = item as? JsonObject ?: continue
                val renderer = obj["musicResponsiveListItemRenderer"] as? JsonObject
                when {
                    renderer != null -> out += renderer
                    !directRendererOnly && obj.containsKey("flexColumns") -> out += obj
                }
            }
        }

        /** Depth-bounded recursive scan for `musicResponsiveListItemRenderer` nodes. */
        private fun collectItemRenderers(node: JsonElement, out: MutableList<JsonObject>, depth: Int) {
            if (depth > MAX_DEPTH) return
            when (node) {
                is JsonObject ->
                    for ((key, value) in node) {
                        if (key == "musicResponsiveListItemRenderer") {
                            (value as? JsonObject)?.let { out += it }
                        } else {
                            collectItemRenderers(value, out, depth + 1)
                        }
                    }

                is JsonArray -> node.forEach { collectItemRenderers(it, out, depth + 1) }
                else -> Unit
            }
        }

        private fun dedupe(renderers: List<JsonObject>): List<SearchHit> {
            val seen = HashSet<String>()
            val hits = ArrayList<SearchHit>(renderers.size)
            for (renderer in renderers) {
                val hit = toHit(renderer) ?: continue
                if (seen.add(hit.id)) hits += hit
            }
            return hits
        }

        /** Map one `musicResponsiveListItemRenderer` to a [SearchHit], or null if unusable. */
        internal fun toHit(renderer: JsonObject): SearchHit? {
            val id = videoId(renderer) ?: playlistId(renderer)
            if (id == null) return null
            val columns = (renderer["flexColumns"] as? JsonArray).orEmpty()
            val title = columnText(columns.getOrNull(0))
            if (title.isBlank()) return null
            val rawArtist = columnText(columns.getOrNull(1))
            // YouTube Music renders podcasts/episodes as "Episode • ..." or
            // "Podcast • ...", which hitType() otherwise mislabels as "Song".
            if (rawArtist.trim().startsWith("Episode • ", ignoreCase = true) ||
                rawArtist.trim().startsWith("Podcast • ", ignoreCase = true)
            ) return null
            val durationMs = parseDuration(rawArtist)
            return SearchHit(
                id = id,
                title = title,
                artist = artistForTyped(rawArtist),
                thumbnailUrl = thumbnailUrl(renderer),
                type = hitType(rawArtist),
                durationMs = durationMs
            )
        }

        /**
         * Parse duration from a raw artist/album/duration column string.
         *
         * The second flexColumn typically contains runs like:
         * "Song • Artist • Album • 3:45" or "Video • Artist • 1:23:45"
         *
         * We extract the last run that matches HH:MM:SS or MM:SS pattern.
         * Returns 0 when no duration is found.
         */
        internal fun parseDuration(raw: String): Int {
            if (raw.isBlank()) return 0
            val runs = raw.split(" • ")
            for (segment in runs.asReversed()) {
                val trimmed = segment.trim()
                // Match HH:MM:SS or MM:SS (and M:SS variants)
                if (Regex("^\\d{1,2}:\\d{2}:\\d{2}$").matches(trimmed)) {
                    // HH:MM:SS
                    val parts = trimmed.split(":").map { it.toInt() }
                    return parts[0] * 3600_000 + parts[1] * 60_000 + parts[2] * 1000
                }
                if (Regex("^\\d{1,2}:\\d{2}$").matches(trimmed)) {
                    // MM:SS
                    val parts = trimmed.split(":").map { it.toInt() }
                    return parts[0] * 60_000 + parts[1] * 1000
                }
            }
            return 0
        }

        /**
         * Best-effort thumbnail URL from a renderer.
         *
         * Walks `thumbnail.musicThumbnailRenderer.thumbnail.thumbnails[]` and returns the
         * `url` of the last (highest-resolution) entry, or null when any link is missing.
         * Pure and testable: operates on an already-parsed [JsonObject], never throws.
         */
        internal fun thumbnailUrl(renderer: JsonObject): String? {
            val thumb = (renderer["thumbnail"] as? JsonObject)
                ?.get("musicThumbnailRenderer") as? JsonObject
                ?: return null
            val inner = thumb.get("thumbnail") as? JsonObject ?: return null
            val array = inner.get("thumbnails") as? JsonArray ?: return null
            val last = array.lastOrNull() as? JsonObject ?: return null
            return (last["url"] as? JsonPrimitive)?.contentOrNull
        }

        /** videoId from `playlistItemData`, the primary navigation endpoint, or a run endpoint. */
        private fun videoId(renderer: JsonObject): String? {
            (renderer["playlistItemData"] as? JsonObject)
                ?.string("videoId")
                ?.takeIf(::isValidVideoId)
                ?.let { return it }
            endpointVideoId(renderer["navigationEndpoint"] as? JsonObject)?.let { return it }
            for (column in (renderer["flexColumns"] as? JsonArray).orEmpty()) {
                val runs = (((column as? JsonObject)
                    ?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject)
                    ?.get("text") as? JsonObject)?.get("runs") as? JsonArray ?: continue
                for (run in runs) {
                    endpointVideoId((run as? JsonObject)?.get("navigationEndpoint") as? JsonObject)
                        ?.let { return it }
                }
            }
            return null
        }

        /**
         * Extract playlist ID from browseId or playlistId fields.
         * YouTube playlist browse IDs start with: PL, UU, LL, OL, or are long browse IDs.
         */
        private fun playlistId(renderer: JsonObject): String? {
            // Check navigationEndpoint.browseEndpoint.browseId
            val endpoint = renderer["navigationEndpoint"] as? JsonObject
            val browseEndpoint = endpoint?.get("browseEndpoint") as? JsonObject
            val browseId = browseEndpoint?.string("browseId")
            if (isValidPlaylistId(browseId)) return browseId

            // Check playlistId field
            val playlistId = renderer["playlistId"] as? JsonPrimitive
            if (playlistId != null) {
                val id = playlistId.contentOrNull
                if (isValidPlaylistId(id)) return id
            }

            return null
        }

        private fun isValidPlaylistId(id: String?): Boolean {
            if (id == null) return false
            // Standard playlist prefixes
            val prefixes = listOf("PL", "UU", "LL", "OL")
            if (prefixes.any { id.startsWith(it) }) return true
            // Long browse IDs (typically 34+ characters)
            return id.length >= 34
        }

        private fun endpointVideoId(endpoint: JsonObject?): String? {
            if (endpoint == null) return null
            for (key in VIDEO_ID_ENDPOINTS) {
                (endpoint[key] as? JsonObject)
                    ?.string("videoId")
                    ?.takeIf(::isValidVideoId)
                    ?.let { return it }
            }
            return null
        }

        private fun columnText(element: JsonElement?): String = runs(element)
            .joinToString(separator = "") { it.string("text").orEmpty() }
            .trim()

        private fun runs(element: JsonElement?): List<JsonObject> {
            val obj = element as? JsonObject ?: return emptyList()
            val column = obj["musicResponsiveListItemFlexColumnRenderer"] as? JsonObject ?: obj
            val text = column["text"] as? JsonObject ?: return emptyList()
            return (text["runs"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?: listOf(text).takeIf { text["text"] is JsonPrimitive }
                ?: emptyList()
        }

        /**
         * Artist cells render as "Artist · Album" or "Artist • Feature".
         * Keep the leading segment: that is the artist.
         */
        internal fun artistText(raw: String): String {
            var value = raw.trim()
            for (separator in ARTIST_SEPARATORS) {
                val index = value.indexOf(separator)
                if (index > 0) value = value.substring(0, index).trim()
            }
            return value.removeSuffix(",").trim()
        }

        /**
         * Extract the type token from a raw artist column text like "Song • Artist",
         * "Video • Artist", "Playlist • ...", or "Album • ...".
         * Returns "Song" when the type is unrecognised.
         */
        internal fun hitType(raw: String): String {
            val trimmed = raw.trim()
            for (typeToken in TYPE_TOKENS) {
                if (trimmed.startsWith(typeToken)) {
                    val after = trimmed.substring(typeToken.length).trim()
                    if (after.isNotEmpty()) return typeToken.trim().trimEnd('•', '·', '–', '-', ',').trim()
                    return "Song"
                }
            }
            return "Song"
        }

        /**
         * Derive the artist name from raw column text that may start with a type token
         * like "Song • Artist" or "Video • Artist". Strips the leading type token before
         * applying the existing artistText logic.
         */
        internal fun artistForTyped(raw: String): String {
            val trimmed = raw.trim()
            // Check for type tokens first
            for (typeToken in TYPE_TOKENS) {
                if (trimmed.startsWith(typeToken)) {
                    val after = trimmed.substring(typeToken.length).trim()
                    if (after.isNotEmpty()) {
                        return artistText(after)
                    }
                    return ""
                }
            }
            // No type token present; artistText already handles separators
            return artistText(trimmed)
        }

        private val TYPE_TOKENS = listOf("Song • ", "Video • ", "Playlist • ", "Album • ")

        internal fun isValidVideoId(id: String): Boolean =
            id.length == 11 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull

        private const val MAX_DEPTH = 24

        private val SHELF_KEYS = listOf(
            "musicShelfRenderer",
            "musicCarouselShelfRenderer",
            "musicImmersiveCarouselShelfRenderer",
            "gridRenderer",
            "musicResponsiveListRenderer"
        )

        private val VIDEO_ID_ENDPOINTS =
            listOf("watchEndpoint", "playerBrowseEndpoint", "watchPlaylistEndpoint")

        private val ARTIST_SEPARATORS = listOf(" • ", " · ", " – ", " - ", ", ")

        private const val TAG = "YouTubeSearch"
    }
}
