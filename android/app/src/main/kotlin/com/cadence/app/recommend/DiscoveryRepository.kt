package com.cadence.app.recommend

import com.cadence.app.source.SearchHit
import com.cadence.app.source.YouTubeSearch
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.random.Random

/**
 * Builds the discovery feature's track lists:
 *  - a pure, deterministic [mix] interleaver (unit-tested, no IO),
 *  - [newFromTopArtists] sourcing via [YouTubeSearch],
 *  - rotating [discoverWeekly] / [dailyMix] playlists persisted to a small JSON cache,
 *  - a round-robin [newReleases] feed for the Home "New from your artists" section.
 *
 * The repository performs file IO directly on the calling context (call sites use
 * `Dispatchers.IO`); it never switches threads itself. Search calls are suspend.
 *
 * NOTE: [YouTubeSearch] has no release-date filter, so [newReleases] is
 * "latest by relevance from your top artists", not true release-date tracking.
 *
 * @param filesDir directory holding `discovery_cache.json` (normally `context.filesDir`).
 * @param searchFn search backend; a suspend function so tests can inject canned hits.
 * @param json     serializer used for the cache document.
 * @param now      injectable clock (epoch millis) so rotation logic is testable.
 */
class DiscoveryRepository(
    private val filesDir: File,
    private val searchFn: suspend (String) -> List<SearchHit>,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val now: () -> Long = System::currentTimeMillis
) {

    /** Convenience wiring for production: delegate to a [YouTubeSearch] instance. */
    constructor(
        filesDir: File,
        search: YouTubeSearch,
        json: Json = Json { ignoreUnknownKeys = true },
        now: () -> Long = System::currentTimeMillis
    ) : this(filesDir, search::search, json, now)

    private val cacheFile = File(filesDir, "discovery_cache.json")

    // --- Pure mix logic -------------------------------------------------------

    /**
     * Deterministically interleave [newTracks] and [playedTracks] into [count] tracks.
     *
     * The requested split is `round(count * newPercent / 100)` new / the rest played,
     * capped by availability and backfilled from the other side when one is short.
     * Each side is shuffled with [Random] seeded by [seed], then the two sides are
     * greedily interleaved so no two same-artist tracks touch when avoidable.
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

        var newCount = Math.round(count * pct / 100.0).toInt().coerceIn(0, count)
        newCount = minOf(newCount, newTracks.size)
        var playedCount = minOf(count - newCount, playedTracks.size)

        // Backfill from whichever side still has capacity.
        if (newCount + playedCount < count) {
            newCount += minOf(count - newCount - playedCount, newTracks.size - newCount)
        }
        if (newCount + playedCount < count) {
            playedCount += minOf(count - newCount - playedCount, playedTracks.size - playedCount)
        }
        if (newCount == 0 && playedCount == 0) return emptyList()

        val rng = Random(seed)
        val poolNew = newTracks.shuffled(rng).take(newCount)
            .map { it.copy(isNew = true) }.toMutableList()
        val poolPlayed = playedTracks.shuffled(rng).take(playedCount)
            .map { it.copy(isNew = false) }.toMutableList()

        val result = ArrayList<DiscoveryTrack>(newCount + playedCount)
        var ni = 0
        var pi = 0
        while (ni < poolNew.size || pi < poolPlayed.size) {
            val newAvailable = ni < poolNew.size
            val playedAvailable = pi < poolPlayed.size
            val last = result.lastOrNull()?.artistKey()
            val newOk = newAvailable && last != poolNew[ni].artistKey()
            val playedOk = playedAvailable && last != poolPlayed[pi].artistKey()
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

        repairArtistAdjacency(result)
        return result
    }

    // --- New-song sourcing ----------------------------------------------------

    /**
     * Collect new tracks by scanning [topArtists] in order (most-played first).
     *
     * Runs `<artist>` and `<artist> songs` per artist, keeps only Song-type hits,
     * drops blank ids, drops ids in [excludeIds], dedupes by id (first artist wins),
     * and stops at [limit]. Best-effort: a failed query is skipped, never thrown
     * (except [CancellationException]).
     */
    suspend fun newFromTopArtists(
        topArtists: List<String>,
        excludeIds: Set<String>,
        limit: Int
    ): List<DiscoveryTrack> {
        if (limit <= 0) return emptyList()
        val seen = HashSet<String>(excludeIds)
        val out = ArrayList<DiscoveryTrack>(limit)
        val artists = topArtists.filter { it.isNotBlank() }.distinct().take(MAX_ARTISTS)

        for (artist in artists) {
            if (out.size >= limit) break
            for (query in listOf(artist, "$artist songs")) {
                if (out.size >= limit) break
                val hits = safeSearch(query)
                for (hit in hits) {
                    if (out.size >= limit) break
                    if (hit.type != "Song") continue
                    if (hit.id.isBlank()) continue
                    if (!seen.add(hit.id)) continue
                    out += DiscoveryTrack(
                        id = hit.id,
                        title = hit.title,
                        artist = hit.artist.ifBlank { artist },
                        thumbnailUrl = hit.thumbnailUrl,
                        isNew = true
                    )
                }
            }
        }
        return out
    }

    /**
     * Home "New from your artists" feed: like [newFromTopArtists] but ordered
     * round-robin across artists (up to ~2 each) so the feed spans artists.
     *
     * NOTE: YouTube search has no date filter — these are the latest by relevance
     * from the given artists, not tracks verified as new by release date.
     */
    suspend fun newReleases(
        topArtists: List<String>,
        excludeIds: Set<String>,
        limit: Int = 10
    ): List<DiscoveryTrack> {
        if (limit <= 0) return emptyList()
        val seen = HashSet<String>(excludeIds)
        val artists = topArtists.filter { it.isNotBlank() }.distinct().take(MAX_ARTISTS)

        val perArtist = ArrayList<List<DiscoveryTrack>>()
        for (artist in artists) {
            val collected = ArrayList<DiscoveryTrack>(PER_ARTIST_CAP)
            for (query in listOf(artist, "$artist songs")) {
                if (collected.size >= PER_ARTIST_CAP) break
                val hits = safeSearch(query)
                for (hit in hits) {
                    if (collected.size >= PER_ARTIST_CAP) break
                    if (hit.type != "Song") continue
                    if (hit.id.isBlank()) continue
                    if (!seen.add(hit.id)) continue
                    collected += DiscoveryTrack(
                        id = hit.id,
                        title = hit.title,
                        artist = hit.artist.ifBlank { artist },
                        thumbnailUrl = hit.thumbnailUrl,
                        isNew = true
                    )
                }
            }
            if (collected.isNotEmpty()) perArtist += collected
        }

        val out = ArrayList<DiscoveryTrack>(limit)
        var round = 0
        while (out.size < limit) {
            var added = false
            for (list in perArtist) {
                if (round < list.size && out.size < limit) {
                    out += list[round]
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
     * top-artist seed for new-track sourcing.
     */
    suspend fun discoverWeekly(
        playedPool: List<DiscoveryTrack>,
        limit: Int = 10,
        force: Boolean = false
    ): List<DiscoveryTrack> {
        val cache = loadCache()
        val epoch = weeklyEpoch(now())
        if (!force && cache.weeklyEpoch == epoch && cache.discoverWeekly.isNotEmpty()) {
            return cache.discoverWeekly.take(limit)
        }

        val percent = WEEKLY_NEW_PERCENT
        val mixed = generateMix(playedPool, percent, limit, seed = epoch)
        saveCache(cache.copy(weeklyEpoch = epoch, discoverWeekly = mixed))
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
        limit: Int = 10,
        force: Boolean = false
    ): List<DiscoveryTrack> {
        if (slot < 0) return emptyList()
        val cache = loadCache()
        val day = dayString(now())
        val fresh = !force &&
            cache.dailyDay == day &&
            slot < cache.dailyMixes.size &&
            cache.dailyMixes[slot].isNotEmpty()
        if (fresh) return cache.dailyMixes[slot].take(limit)

        val base = if (cache.dailyDay == day) cache.dailyMixes.toMutableList() else mutableListOf()
        while (base.size <= slot) base.add(emptyList())

        val percent = DAILY_NEW_PERCENT
        val mixed = generateMix(playedPool, percent, limit, seed = daySeed(day, slot))
        base[slot] = mixed
        saveCache(cache.copy(dailyDay = day, dailyMixes = base))
        return mixed
    }

    // --- Internals ------------------------------------------------------------

    private suspend fun generateMix(
        playedPool: List<DiscoveryTrack>,
        percent: Int,
        limit: Int,
        seed: Long
    ): List<DiscoveryTrack> {
        val neededNew = Math.round(limit * percent / 100.0).toInt()
        val exclude = playedPool.map { it.id }.toSet()
        val topArtists = topArtistsFrom(playedPool)
        val newTracks = newFromTopArtists(topArtists, exclude, maxOf(neededNew, limit))
        return mix(newTracks, playedPool, percent, limit, seed)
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

    private suspend fun safeSearch(query: String): List<SearchHit> =
        try {
            searchFn(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emptyList()
        }

    /** Repair rare adjacent same-artist pairs left by the greedy interleave. */
    private fun repairArtistAdjacency(list: MutableList<DiscoveryTrack>) {
        for (i in 1 until list.size) {
            if (list[i - 1].artistKey() != list[i].artistKey()) continue
            for (j in i + 1 until list.size) {
                if (list[j].artistKey() == list[i - 1].artistKey()) continue
                val tmp = list[i]
                list[i] = list[j]
                list[j] = tmp
                val okI = (i - 1 < 0 || list[i - 1].artistKey() != list[i].artistKey()) &&
                    (i + 1 >= list.size || list[i + 1].artistKey() != list[i].artistKey())
                val okJ = (j - 1 < 0 || list[j - 1].artistKey() != list[j].artistKey()) &&
                    (j + 1 >= list.size || list[j + 1].artistKey() != list[j].artistKey())
                if (okI && okJ) break
                // Revert and keep looking.
                val back = list[i]
                list[i] = list[j]
                list[j] = back
            }
        }
    }

    private fun DiscoveryTrack.artistKey(): String =
        artist.trim().lowercase().ifBlank { "\u0000$id" }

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

    private fun saveCache(cache: DiscoveryCache) {
        try {
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(json.encodeToString(cache))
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
        const val DAY_MS = 86_400_000L
        const val MAX_ARTISTS = 8
        const val PER_ARTIST_CAP = 2
        const val WEEKLY_NEW_PERCENT = 75
        const val DAILY_NEW_PERCENT = 50
    }
}
