package com.cadence.app.recommend

import com.cadence.app.source.SearchHit
import com.cadence.app.source.iTunesSearch
import com.cadence.app.source.YouTubeSearch
import com.cadence.app.source.genre.CatalogEntry
import com.cadence.app.playback.SongFilters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.random.Random

/**
 * Most frequent genres in a local catalog snapshot, followed by the user's saved
 * genre preferences (deduplicated, case-insensitively, first display form wins).
 * Pure and JVM-testable; returns at most [limit] genres (default ~5).
 */
fun topGenresFrom(
    catalogEntries: Map<String, CatalogEntry>,
    preferredGenres: List<String>,
    limit: Int = 5
): List<String> {
    if (limit <= 0) return emptyList()
    // normalized key -> (display form, number of catalog entries with this genre)
    val found = LinkedHashMap<String, Pair<String, Int>>()
    for (entry in catalogEntries.values) {
        val raw = entry.genre.trim()
        if (raw.isEmpty()) continue
        val key = normalizeGenre(raw)
        val (display, count) = found[key] ?: (raw to 0)
        found[key] = display to (count + 1)
    }
    val ordered = found.entries
        .sortedWith(compareByDescending<Map.Entry<String, Pair<String, Int>>> { it.value.second }.thenBy { it.key })
        .map { it.value.first }
        .toMutableList()
    for (preferred in preferredGenres) {
        val raw = preferred.trim()
        if (raw.isEmpty()) continue
        val key = normalizeGenre(raw)
        if (found.containsKey(key)) continue
        found[key] = raw to 0
        ordered += raw
    }
    return ordered.take(limit).toList()
}

/** Genre fallback derived from already-classified played tracks (no network/catalog IO). */
fun topGenresFromTracks(tracks: List<DiscoveryTrack>, limit: Int = 5): List<String> {
    if (limit <= 0) return emptyList()
    val found = LinkedHashMap<String, Pair<String, Int>>()
    for (track in tracks) {
        val raw = track.genre?.trim().takeUnless { it.isNullOrEmpty() } ?: continue
        val key = normalizeGenre(raw)
        val (display, count) = found[key] ?: (raw to 0)
        found[key] = display to (count + 1)
    }
    return found.entries
        .sortedWith(compareByDescending<Map.Entry<String, Pair<String, Int>>> { it.value.second }.thenBy { it.key })
        .map { it.value.first }
        .take(limit)
        .toList()
}

private fun normalizeGenre(value: String): String =
    value.trim().lowercase().replace(Regex("\\s+"), " ")

/**
 * Builds the discovery feature's track lists:
 *  - a pure, deterministic [mix] interleaver (unit-tested, no IO),
 *  - [newFromTopArtists] / [newReleases] sourcing via [YouTubeSearch] from both
 *    top artists and top genres,
 *  - rotating [discoverWeekly] / [dailyMix] playlists persisted to a small JSON cache.
 *
 * The repository performs file IO directly on the calling context (call sites use
 * `Dispatchers.IO`); it never switches threads itself. Search calls are suspend.
 *
 * NOTE: [YouTubeSearch] has no release-date filter, so [newReleases] is
 * "latest by relevance", not true release-date tracking.
 *
 * @param filesDir    directory holding `discovery_cache.json` (normally `context.filesDir`).
 * @param searchFn    search backend; a suspend function so tests can inject canned hits.
 * @param json        serializer used for the cache document.
 * @param now         injectable clock (epoch millis) so rotation logic is testable.
 * @param genreLookup optional local-catalog lookup `(title, artist) -> genre?`. When absent,
 *                    artist-sourced hits keep a null genre (genre-query hits are tagged
 *                    with the genre they were searched for).
 */
class DiscoveryRepository(
    private val filesDir: File,
    private val searchFn: suspend (String) -> List<SearchHit>,
    /** Optional free-public-API search backend; when absent, discovery falls back to [searchFn]. */
    private val iTunesSearch: iTunesSearch? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val now: () -> Long = System::currentTimeMillis,
    private val genreLookup: (title: String, artist: String) -> String? = { _, _ -> null },
    isDisliked: (title: String, artist: String) -> Boolean = { _, _ -> false }
) {

    /**
     * Predicate deciding whether a track is excluded from EVERY automated path
     * (new-song sourcing, mixes, cached playlists). Call sites may set it once via
     * [setDislikedPredicate]; a constructor value also works (e.g. pure tests).
     * Volatile so a predicate installed on the main thread is visible to IO workers.
     */
    @Volatile
    private var dislikedPredicate: (String, String) -> Boolean = isDisliked

    /** Install/replace the disliked-track predicate (idempotent; call before discovery). */
    fun setDislikedPredicate(predicate: (title: String, artist: String) -> Boolean) {
        dislikedPredicate = predicate
    }

    /** Convenience wiring for production: delegate to a [YouTubeSearch] instance. */
    constructor(
        filesDir: File,
        search: YouTubeSearch,
        iTunesSearch: iTunesSearch? = null,
        json: Json = Json { ignoreUnknownKeys = true },
        now: () -> Long = System::currentTimeMillis,
        genreLookup: (title: String, artist: String) -> String? = { _, _ -> null },
        isDisliked: (title: String, artist: String) -> Boolean = { _, _ -> false }
    ) : this(filesDir, search::search, iTunesSearch, json, now, genreLookup, isDisliked)

    private val cacheFile = File(filesDir, "discovery_cache.json")

    private fun isDislikedTrack(track: DiscoveryTrack): Boolean =
        dislikedPredicate(track.title, track.artist)

    // --- Pure mix logic -------------------------------------------------------

    /**
     * Deterministically interleave [newTracks] and [playedTracks] into [count] tracks.
     *
     * The requested split is `round(count * newPercent / 100)` new / the rest played,
     * capped by availability and backfilled from the other side when one is short.
     * Each side is shuffled with [Random] seeded by [seed], then the two sides are
     * greedily interleaved so no two same-artist tracks touch when avoidable — and,
     * whenever a genre is known, no two same-genre tracks touch either (round-robin
     * across genre buckets, with artist adjacency handled the same way). Unknown
     * genres never block a placement, so old genre-less tracks behave exactly as before.
     *
     * Pure: no IO, no Android, reproducible for a given [seed].
     */
    fun mix(
        newTracks: List<DiscoveryTrack>,
        playedTracks: List<DiscoveryTrack>,
        newPercent: Int,
        count: Int,
        seed: Long
    ): List<DiscoveryTrack> {
        if (count <= 0) return emptyList()
        val pct = newPercent.coerceIn(0, 100)
        // Drop aggregators and disliked tracks from both input lists. This is the
        // final funnel for Recommended / Discover Weekly / Daily Mixes, so it
        // catches compilation titles that slipped in from cached played pools too.
        val filteredNew = newTracks.filterNot { isDislikedTrack(it) || SongFilters.isNonMusic(it.title, it.artist) }
        val filteredPlayed = playedTracks.filterNot { isDislikedTrack(it) || SongFilters.isNonMusic(it.title, it.artist) }

        var newCount = Math.round(count * pct / 100.0).toInt().coerceIn(0, count)
        newCount = minOf(newCount, filteredNew.size)
        var playedCount = minOf(count - newCount, filteredPlayed.size)

        // Backfill from whichever side still has capacity.
        if (newCount + playedCount < count) {
            newCount += minOf(count - newCount - playedCount, filteredNew.size - newCount)
        }
        if (newCount + playedCount < count) {
            playedCount += minOf(count - newCount - playedCount, filteredPlayed.size - playedCount)
        }
        if (newCount == 0 && playedCount == 0) return emptyList()

        val rng = Random(seed)
        val poolNew = filteredNew.shuffled(rng).take(newCount)
            .map { it.copy(isNew = true) }.toMutableList()
        val poolPlayed = filteredPlayed.shuffled(rng).take(playedCount)
            .map { it.copy(isNew = false) }.toMutableList()

        val result = ArrayList<DiscoveryTrack>(newCount + playedCount)
        var ni = 0
        var pi = 0
        while (ni < poolNew.size || pi < poolPlayed.size) {
            val newAvailable = ni < poolNew.size
            val playedAvailable = pi < poolPlayed.size
            val last = result.lastOrNull()
            val newOk = newAvailable && !clashes(last, poolNew[ni])
            val playedOk = playedAvailable && !clashes(last, poolPlayed[pi])
            val newRemaining = poolNew.size - ni
            val playedRemaining = poolPlayed.size - pi

            val takeNew = when {
                !newAvailable -> false
                !playedAvailable -> true
                newOk && !playedOk -> true
                playedOk && !newOk -> false
                else -> newRemaining >= playedRemaining
            }
            if (takeNew) result += poolNew[ni++] else result += poolPlayed[pi++]
        }

        repairAdjacency(result)
        return result
    }

    // --- New-song sourcing ----------------------------------------------------

    /** One search query and the bucket it feeds (artist name or `genre:<name>`). */
    private data class QuerySource(
        val bucket: String,
        val query: String,
        val genre: String? = null
    )

    /** A collected hit plus the signals used for ranking before the final trim. */
    private data class Candidate(
        val track: DiscoveryTrack,
        val bucket: String,
        val genreQuery: Boolean,
        val catalogMatch: Boolean
    )

    /**
     * Collect new tracks by scanning [topArtists] in order (most-played first) and,
     * when [topGenres] are supplied, additionally scanning each genre with
     * `"<genre> music mix"` / `"<genre> songs"`.
     *
     * Hits are filtered to Song type, blank/excluded ids are dropped, ids are deduped
     * (first hit wins — artist queries lead, so the artist attribution wins ties),
     * genre-query hits are tagged with their query genre, and artist hits keep null
     * unless the optional local [genreLookup] knows the genre. Candidates are ranked
     * with local-catalog genre matches first, then genre-query and artist hits
     * interleaved. Best-effort: a failed query is skipped, never thrown (except
     * [CancellationException]). With no [topGenres], the original artist-only plan
     * and ordering are preserved.
     */
    suspend fun newFromTopArtists(
        topArtists: List<String>,
        preferredArtists: List<String> = emptyList(),
        excludeIds: Set<String>,
        limit: Int,
        topGenres: List<String> = emptyList()
    ): List<DiscoveryTrack> {
        if (limit <= 0) return emptyList()
        val wanted = topGenres.map(::normalizeGenre).toSet()
        val sources = querySources(topArtists, preferredArtists, topGenres)
        val candidates = collect(sources, HashSet(excludeIds), Int.MAX_VALUE, wanted)
        return rankCandidates(candidates, wanted).take(limit)
    }

    /**
     * Home "New from your artists" feed: same artist + genre sourcing as
     * [newFromTopArtists], but ordered round-robin across buckets (up to ~2 each)
     * so the feed spans both artists and genres.
     *
     * NOTE: YouTube search has no date filter — these are the latest by relevance,
     * not tracks verified as new by release date.
     */
    suspend fun newReleases(
        topArtists: List<String>,
        preferredArtists: List<String> = emptyList(),
        excludeIds: Set<String>,
        limit: Int = 10,
        topGenres: List<String> = emptyList()
    ): List<DiscoveryTrack> {
        if (limit <= 0) return emptyList()
        val wanted = topGenres.map(::normalizeGenre).toSet()
        val sources = querySources(topArtists, preferredArtists, topGenres)
        val candidates = collect(sources, HashSet(excludeIds), PER_ARTIST_CAP, wanted)

        val buckets = LinkedHashMap<String, MutableList<Candidate>>()
        for (candidate in candidates) {
            buckets.getOrPut(candidate.bucket) { ArrayList(PER_ARTIST_CAP) } += candidate
        }
        // Local-catalog matches lead inside each bucket; genre and artist buckets
        // alternate so neither source monopolises the feed.
        for (list in buckets.values) {
            list.sortBy { if (it.catalogMatch) 0 else 1 }
        }
        val keys = interleaveBuckets(buckets.keys.toList())

        val out = ArrayList<DiscoveryTrack>(limit)
        var round = 0
        while (out.size < limit) {
            var added = false
            for (key in keys) {
                val list = buckets[key] ?: continue
                if (round < list.size && out.size < limit) {
                    out += list[round].track
                    added = true
                }
            }
            if (!added) break
            round++
        }
        return out
    }

    // --- Rotating playlists ---------------------------------------------------

    /**
     * Discover Weekly: 75% new / 25% played, rotating weekly. Regenerates when the
     * stored `weeklyEpoch` differs from the current one; returns the cached list when
     * fresh (unless [force]). [playedPool] supplies both the played side and the
     * top-artist/top-genre seed for new-track sourcing.
     */
    suspend fun discoverWeekly(
        playedPool: List<DiscoveryTrack>,
        limit: Int = MIX_SIZE,
        force: Boolean = false,
        topGenres: List<String> = emptyList(),
        preferredArtists: List<String> = emptyList()
    ): List<DiscoveryTrack> {
        val cache = loadCache()
        val epoch = weeklyEpoch(now())
        if (!force && cache.version >= CACHE_VERSION &&
            cache.weeklyEpoch == epoch && cache.discoverWeekly.isNotEmpty()
        ) {
            // Filter cached entries too: older builds may have saved aggregators.
            return cache.discoverWeekly.take(limit)
                .filterNot { isDislikedTrack(it) || SongFilters.isNonMusic(it.title, it.artist) }
        }

        val percent = WEEKLY_NEW_PERCENT
        val mixed = generateMix(playedPool, percent, limit, seed = epoch, topGenres = topGenres, preferredArtists = preferredArtists)
        saveCache { it.copy(weeklyEpoch = epoch, discoverWeekly = mixed) }
        return mixed
    }

    /**
     * Daily Mix [slot]: 50% new / 50% played, rotating daily. [slot] indexes the cache
     * entry (mix 1 vs 2). Regenerates when the stored day differs from today's day;
     * returns the cached list when fresh (unless [force]).
     */
    suspend fun dailyMix(
        slot: Int,
        playedPool: List<DiscoveryTrack>,
        limit: Int = MIX_SIZE,
        force: Boolean = false,
        topGenres: List<String> = emptyList(),
        preferredArtists: List<String> = emptyList()
    ): List<DiscoveryTrack> {
        if (slot < 0) return emptyList()
        val cache = loadCache()
        val day = dayString(now())
        val fresh = !force &&
            cache.version >= CACHE_VERSION &&
            cache.dailyDay == day &&
            slot < cache.dailyMixes.size &&
            cache.dailyMixes[slot].isNotEmpty()
        if (fresh) return cache.dailyMixes[slot].take(limit)
            .filterNot { isDislikedTrack(it) || SongFilters.isNonMusic(it.title, it.artist) }

        val percent = DAILY_NEW_PERCENT
        val mixed = generateMix(playedPool, percent, limit, seed = daySeed(day, slot), topGenres = topGenres, preferredArtists = preferredArtists)
        saveCache { current ->
            // Decide freshness from the LATEST cache under the lock, so concurrent
            // dailyMix(0)/dailyMix(1) calls never clobber each other's slots.
            val base = if (current.dailyDay == day && current.version >= CACHE_VERSION) {
                current.dailyMixes.toMutableList()
            } else mutableListOf()
            while (base.size <= slot) base.add(emptyList())
            base[slot] = mixed
            current.copy(dailyDay = day, dailyMixes = base)
        }
        return mixed
    }

    // --- Internals ------------------------------------------------------------

    private suspend fun generateMix(
        playedPool: List<DiscoveryTrack>,
        percent: Int,
        limit: Int,
        seed: Long,
        topGenres: List<String>,
        preferredArtists: List<String> = emptyList()
    ): List<DiscoveryTrack> {
        val playedPoolFiltered = playedPool.filterNot {
            isDislikedTrack(it) || SongFilters.isNonMusic(it.title, it.artist)
        }
        val neededNew = Math.round(limit * percent / 100.0).toInt()
        val exclude = playedPoolFiltered.map { it.id }.toSet()
        val topArtists = topArtistsFrom(playedPoolFiltered)
        // A genre carried on the pool tracks is a valid fallback when the call site
        // has not yet derived genres from the catalogue/settings.
        val genres = topGenres.ifEmpty { topGenresFromTracks(playedPoolFiltered) }
        val newTracks = newFromTopArtists(topArtists, preferredArtists, exclude, maxOf(neededNew, limit), genres)
        return mix(newTracks, playedPoolFiltered, percent, limit, seed)
    }

    /**
     * Artist queries keep the original two-per-artist plan when no genres are known.
     * With genres, genre and artist queries alternate and the combined plan is capped
     * at [MAX_SEARCH_QUERIES] so discovery stays cheap. Each genre contributes at least
     * one query, alternating the "music mix" / "songs" templates by genre index.
     */
    private fun querySources(
        topArtists: List<String>,
        preferredArtists: List<String>,
        topGenres: List<String>
    ): List<QuerySource> {
        val artists = topArtists.filter { it.isNotBlank() }.distinct().take(MAX_ARTISTS)
        val preferred = preferredArtists.filter { it.isNotBlank() }.distinct().take(MAX_ARTISTS)
        val artistQueries = artists.flatMap { artist ->
            listOf(QuerySource(artist, artist), QuerySource(artist, "$artist songs"))
        }
        // Preferred artists get boosted: their queries go first and are capped higher
        val preferredArtistQueries = preferred.flatMap { artist ->
            listOf(QuerySource(artist, artist), QuerySource(artist, "$artist songs"))
        }
        val genres = topGenres.filter { it.isNotBlank() }.distinct().take(MAX_GENRES)
        if (genres.isEmpty()) return preferredArtistQueries + artistQueries

        val genreQueries = genres.flatMapIndexed { index, genre ->
            // Avoid the "music mix" query: YouTube returns compilation/mix videos
            // for it (song aggregators). Both templates ask for individual songs.
            val first = "$genre songs"
            val second = "$genre music"
            val ordered = if (index % 2 == 0) listOf(first, second) else listOf(second, first)
            ordered.map { query -> QuerySource("genre:$genre", query, genre) }
        }

        val out = ArrayList<QuerySource>(MAX_SEARCH_QUERIES)
        var pi = 0
        var ai = 0
        var gi = 0
        while (out.size < MAX_SEARCH_QUERIES && (pi < preferredArtistQueries.size || ai < artistQueries.size || gi < genreQueries.size)) {
            if (pi < preferredArtistQueries.size) out += preferredArtistQueries[pi++]
            if (out.size >= MAX_SEARCH_QUERIES) break
            if (ai < artistQueries.size) out += artistQueries[ai++]
            if (out.size >= MAX_SEARCH_QUERIES) break
            if (gi < genreQueries.size) out += genreQueries[gi++]
        }
        return out
    }

    /** Runs the query plan, dedupes globally, and caps each bucket for [newReleases]. */
    private suspend fun collect(
        sources: List<QuerySource>,
        seen: HashSet<String>,
        perBucketCap: Int,
        wantedGenres: Set<String>
    ): List<Candidate> {
        val perBucket = HashMap<String, Int>()
        val out = ArrayList<Candidate>()
        for (source in sources) {
            if ((perBucket[source.bucket] ?: 0) >= perBucketCap) continue
            val hits = safeSearch(source.query)
            for (hit in hits) {
                if ((perBucket[source.bucket] ?: 0) >= perBucketCap) break
                if (hit.type !in setOf("Song", "Video")) continue
                if (hit.id.isBlank()) continue
                // Drop song aggregators, podcasts/episodes, and tracks over 6 minutes.
                if (SongFilters.isNonMusic(hit.title, hit.artist)) continue
                if (!SongFilters.passesDurationFilter(hit.durationMs)) continue
                if (dislikedPredicate(hit.title, hit.artist)) continue
                if (!seen.add(hit.id)) continue

                val artist = hit.artist.ifBlank { source.bucket.removePrefix("genre:") }
                val catalogGenre = runCatching { genreLookup(hit.title, artist) }.getOrNull()
                    ?.trim()?.takeIf { it.isNotEmpty() }
                val genre = source.genre ?: catalogGenre
                val track = DiscoveryTrack(
                    id = hit.id,
                    title = hit.title,
                    artist = artist,
                    thumbnailUrl = hit.thumbnailUrl,
                    isNew = true,
                    genre = genre
                )
                perBucket[source.bucket] = (perBucket[source.bucket] ?: 0) + 1
                out += Candidate(
                    track = track,
                    bucket = source.bucket,
                    genreQuery = source.genre != null,
                    catalogMatch = catalogGenre != null && normalizeGenre(catalogGenre) in wantedGenres
                )
            }
        }
        // Near-duplicate title dedupe (prefer entry with artist)
        return deduplicateCandidates(out)
    }

    /**
     * Deduplicates candidates by near-equal titles (token Jaccard >= 0.95),
     * preferring the entry that has a non-blank artist.
     */
    private fun deduplicateCandidates(candidates: List<Candidate>): List<Candidate> {
        if (candidates.isEmpty()) return candidates
        return SongFilters.deduplicate(
            candidates,
            getTitle = { it.track.title },
            getArtist = { it.track.artist }
        )
    }

    /**
     * Local-catalog genre matches first; otherwise genre-query hits and artist hits
     * are interleaved, so a genre result never buries a genuinely similar artist hit.
     */
    private fun rankCandidates(candidates: List<Candidate>, wantedGenres: Set<String>): List<DiscoveryTrack> {
        if (candidates.isEmpty()) return emptyList()
        if (wantedGenres.isEmpty()) return candidates.map { it.track }
        val matched = candidates.filter { it.catalogMatch }
        val rest = candidates.filterNot { it.catalogMatch }
        val interleaved = interleave(rest.filter { it.genreQuery }, rest.filterNot { it.genreQuery })
        return (matched + interleaved).map { it.track }
    }

    /** Alternating elements of [a] and [b], [a] first; the remainder is appended. */
    private fun interleave(a: List<Candidate>, b: List<Candidate>): List<Candidate> {
        val out = ArrayList<Candidate>(a.size + b.size)
        var i = 0
        while (i < a.size || i < b.size) {
            if (i < a.size) out += a[i]
            if (i < b.size) out += b[i]
            i++
        }
        return out
    }

    /** Genre buckets and artist buckets alternate, keeping the original order within each kind. */
    private fun interleaveBuckets(keys: List<String>): List<String> {
        val genres = keys.filter { it.startsWith("genre:") }
        val artists = keys.filterNot { it.startsWith("genre:") }
        if (genres.isEmpty() || artists.isEmpty()) return keys
        val out = ArrayList<String>(keys.size)
        for (i in 0 until maxOf(genres.size, artists.size)) {
            if (i < genres.size) out += genres[i]
            if (i < artists.size) out += artists[i]
        }
        return out
    }

    private fun topArtistsFrom(playedPool: List<DiscoveryTrack>, max: Int = MAX_ARTISTS): List<String> =
        playedPool.asSequence()
            .map { it.artist.trim() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }
            .take(max)
            .toList()

    private suspend fun safeSearch(query: String): List<SearchHit> {
        try {
            // Try iTunes first (free public API, no OAuth/Premium requirement).
            iTunesSearch?.let { it ->
                val iTunesResult = runCatching { it.search(query) }
                if (iTunesResult.isSuccess && iTunesResult.getOrNull()?.isNotEmpty() == true) {
                    return iTunesResult.getOrNull()?.take(50) ?: emptyList()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Fall through to YouTube below
        }
        // Fall back to YouTube Music search.
        return runCatching { withContext(Dispatchers.IO) { searchFn(query) } }.getOrElse { emptyList() }
    }

    /** Two tracks clash when they share an artist, or both have the same known genre. */
    private fun clashes(a: DiscoveryTrack?, b: DiscoveryTrack): Boolean {
        if (a == null) return false
        if (a.artistKey() == b.artistKey()) return true
        val aGenre = a.genreKey() ?: return false
        return aGenre == b.genreKey()
    }

    /** Repair rare adjacent clashes left by the greedy interleave. */
    private fun repairAdjacency(list: MutableList<DiscoveryTrack>) {
        for (i in 1 until list.size) {
            if (!clashes(list[i - 1], list[i])) continue
            for (j in i + 1 until list.size) {
                if (clashes(list[i - 1], list[j])) continue
                swap(list, i, j)
                val okI = (i - 1 < 0 || !clashes(list[i - 1], list[i])) &&
                    (i + 1 >= list.size || !clashes(list[i], list[i + 1]))
                val okJ = (j - 1 < 0 || !clashes(list[j - 1], list[j])) &&
                    (j + 1 >= list.size || !clashes(list[j], list[j + 1]))
                if (okI && okJ) break
                // Revert and keep looking.
                swap(list, i, j)
            }
        }
    }

    private fun swap(list: MutableList<DiscoveryTrack>, i: Int, j: Int) {
        val tmp = list[i]
        list[i] = list[j]
        list[j] = tmp
    }

    private fun DiscoveryTrack.artistKey(): String =
        artist.trim().lowercase().ifBlank { "\u0000$id" }

    private fun DiscoveryTrack.genreKey(): String? =
        genre?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    private fun weeklyEpoch(nowMs: Long): Long =
        Math.floorDiv(Math.floorDiv(nowMs, DAY_MS), 7L)

    private fun dayString(nowMs: Long): String =
        dayStringFromEpochDay(Math.floorDiv(nowMs, DAY_MS))

    private fun daySeed(day: String, slot: Int): Long =
        day.hashCode().toLong() * 1_000L + slot

    /** Howard Hinnant's civil-from-days conversion: pure, no java.time / API-level dependency. */
    private fun dayStringFromEpochDay(epochDay: Long): String {
        val z = epochDay + 719468L
        val era = Math.floorDiv(z, 146097L)
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val d = doy - (153L * mp + 2L) / 5L + 1L
        val m = if (mp < 10L) mp + 3L else mp - 9L
        val year = if (m <= 2L) y + 1L else y
        return buildString {
            append(year.toString().padStart(4, '0'))
            append('-')
            append(m.toString().padStart(2, '0'))
            append('-')
            append(d.toString().padStart(2, '0'))
        }
    }

    private fun loadCache(): DiscoveryCache {
        if (!cacheFile.exists()) return DiscoveryCache()
        return try {
            json.decodeFromString<DiscoveryCache>(cacheFile.readText())
        } catch (e: Exception) {
            DiscoveryCache()
        }
    }

    /**
     * Merges [update] into the latest cache on disk under a lock.
     *
     * HomeScreen runs discoverWeekly and dailyMix(0/1) concurrently; a plain
     * `saveCache(cache.copy(...))` from a stale snapshot clobbers the other
     * calls' results (leaving e.g. a 10-song weekly next to a 50-song daily).
     */
    @Synchronized
    private fun saveCache(update: (DiscoveryCache) -> DiscoveryCache) {
        try {
            cacheFile.parentFile?.mkdirs()
            val merged = update(loadCache()).copy(version = CACHE_VERSION)
            cacheFile.writeText(json.encodeToString(merged))
        } catch (e: Exception) {
            // Best-effort: a failed cache write must never break playback/discovery.
        }
    }

    /** Small, forward-compatible cache document. Unknown/missing fields are tolerated. */
    @Serializable
    private data class DiscoveryCache(
        val version: Int = 1,
        val dailyDay: String = "",
        val weeklyEpoch: Long = -1L,
        val dailyMixes: List<List<DiscoveryTrack>> = emptyList(),
        val discoverWeekly: List<DiscoveryTrack> = emptyList()
    )

    private companion object {
        /** Target size of Discover Weekly and each Daily Mix. */
        const val MIX_SIZE = 50
        /** Bumped when the mix size or cache merging changes so old mixes regenerate once. */
        const val CACHE_VERSION = 4
        const val DAY_MS = 86_400_000L
        const val MAX_ARTISTS = 8
        const val MAX_GENRES = 5
        const val MAX_SEARCH_QUERIES = 4
        const val PER_ARTIST_CAP = 2
        const val WEEKLY_NEW_PERCENT = 75
        const val DAILY_NEW_PERCENT = 50
    }
}
