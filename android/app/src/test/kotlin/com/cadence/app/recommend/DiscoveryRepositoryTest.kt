package com.cadence.app.recommend

import com.cadence.app.source.SearchHit
import com.cadence.app.source.genre.CatalogEntry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiscoveryRepositoryTest {

    private val tmpDir = File(
        File(System.getProperty("java.io.tmpdir") ?: "/tmp"),
        "cadence_distest_${System.nanoTime()}"
    )

    private val noSearch: suspend (String) -> List<SearchHit> = { emptyList() }

    private fun repo(now: () -> Long = System::currentTimeMillis): DiscoveryRepository {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        return DiscoveryRepository(tmpDir, noSearch, null, Json { ignoreUnknownKeys = true }, now)
    }

    private fun track(id: String, artist: String, isNew: Boolean = false) =
        DiscoveryTrack(id = id, title = "T-$id", artist = artist, thumbnailUrl = null, isNew = isNew)

    private fun uniqTracks(prefix: String, n: Int, isNew: Boolean = false) =
        (1..n).map { track("$prefix$it", "Artist $prefix$it", isNew) }

    private fun hit(id: String, artist: String, type: String = "Song") =
        SearchHit(id = id, title = "T-$id", artist = artist, thumbnailUrl = null, type = type)

    private fun newCount(list: List<DiscoveryTrack>) = list.count { it.isNew }
    private fun playedCount(list: List<DiscoveryTrack>) = list.count { !it.isNew }

    // --- mix ratio math -------------------------------------------------------

    @Test
    fun `mix 25 percent new over 20 yields 5 new and 15 played`() {
        val mixed = repo().mix(
            newTracks = uniqTracks("n", 30),
            playedTracks = uniqTracks("p", 30),
            newPercent = 25,
            count = 20,
            seed = 1L
        )
        assertEquals(20, mixed.size)
        assertEquals(5, newCount(mixed))
        assertEquals(15, playedCount(mixed))
    }

    @Test
    fun `mix 50 50 over 10 yields 5 and 5`() {
        val mixed = repo().mix(
            newTracks = uniqTracks("n", 20),
            playedTracks = uniqTracks("p", 20),
            newPercent = 50,
            count = 10,
            seed = 2L
        )
        assertEquals(10, mixed.size)
        assertEquals(5, newCount(mixed))
        assertEquals(5, playedCount(mixed))
    }

    @Test
    fun `mix 75 percent new over 10 yields 8 new and 2 played`() {
        val mixed = repo().mix(
            newTracks = uniqTracks("n", 20),
            playedTracks = uniqTracks("p", 20),
            newPercent = 75,
            count = 10,
            seed = 3L
        )
        assertEquals(10, mixed.size)
        assertEquals(8, newCount(mixed))
        assertEquals(2, playedCount(mixed))
    }

    @Test
    fun `mix backfills from played when new pool is short`() {
        val mixed = repo().mix(
            newTracks = uniqTracks("n", 3),
            playedTracks = uniqTracks("p", 20),
            newPercent = 75,
            count = 10,
            seed = 4L
        )
        assertEquals(10, mixed.size)
        assertEquals(3, newCount(mixed))
        assertEquals(7, playedCount(mixed))
    }

    @Test
    fun `mix backfills from new when played pool is short`() {
        val mixed = repo().mix(
            newTracks = uniqTracks("n", 20),
            playedTracks = uniqTracks("p", 2),
            newPercent = 25,
            count = 10,
            seed = 5L
        )
        assertEquals(10, mixed.size)
        assertEquals(8, newCount(mixed))
        assertEquals(2, playedCount(mixed))
    }

    @Test
    fun `mix with empty pools is empty`() {
        val mixed = repo().mix(emptyList(), emptyList(), newPercent = 50, count = 10, seed = 6L)
        assertTrue(mixed.isEmpty())
    }

    @Test
    fun `mix is deterministic for the same seed`() {
        val newTracks = uniqTracks("n", 12)
        val playedTracks = uniqTracks("p", 12)
        val a = repo().mix(newTracks, playedTracks, 50, 10, seed = 42L)
        val b = repo().mix(newTracks, playedTracks, 50, 10, seed = 42L)
        assertEquals(a, b)
    }

    @Test
    fun `mix avoids adjacent same-artist tracks when possible`() {
        val newTracks = (1..3).map { track("x$it", "X") }
        val playedTracks = (1..2).map { track("y$it", "Y") }
        val mixed = repo().mix(newTracks, playedTracks, newPercent = 60, count = 5, seed = 7L)
        assertEquals(5, mixed.size)
        for (i in 1 until mixed.size) {
            assertFalse(
                mixed[i].artist == mixed[i - 1].artist,
                "adjacent same artist at $i: ${mixed.map { it.artist }}"
            )
        }
    }

    // --- new-track sourcing ---------------------------------------------------

    @Test
    fun `newFromTopArtists filters blanks seen ids and non-song hits`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val results = mapOf(
            "A" to listOf(
                hit("a1", "A"),
                hit("", "A"),
                hit("seen", "A"),
                hit("a1", "A"),
                hit("v1", "A", type = "Playlist")
            )
        )
        val search: suspend (String) -> List<SearchHit> = { q -> results[q].orEmpty() }
        val repo = DiscoveryRepository(tmpDir, search, null, Json { ignoreUnknownKeys = true })

        val out = repo.newFromTopArtists(listOf("A"), emptyList(), setOf("seen"), 10)

        assertEquals(listOf("a1"), out.map { it.id })
        assertTrue(out.all { it.isNew })
    }

    @Test
    fun `newReleases spans artists round-robin up to two each`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val results = mapOf(
            "A" to (1..3).map { hit("a$it", "A") },
            "B" to (1..3).map { hit("b$it", "B") }
        )
        val search: suspend (String) -> List<SearchHit> = { q -> results[q].orEmpty() }
        val repo = DiscoveryRepository(tmpDir, search, null, Json { ignoreUnknownKeys = true })

        val out = repo.newReleases(listOf("A", "B"), emptyList(), emptySet(), limit = 4)

        assertEquals(listOf("a1", "b1", "a2", "b2"), out.map { it.id })
    }

    // --- rotation -------------------------------------------------------------

    private fun discoveryResults(): Map<String, List<SearchHit>> = mapOf(
        "Artist A" to (1..4).map { hit("a1_$it", "Artist A") },
        "Artist A songs" to (1..4).map { hit("a2_$it", "Artist A") },
        "Artist B" to (1..4).map { hit("b1_$it", "Artist B") },
        "Artist B songs" to (1..4).map { hit("b2_$it", "Artist B") }
    )

    private fun playedPool() = listOf(
        track("p1", "Artist A"),
        track("p2", "Artist B"),
        track("p3", "Artist A"),
        track("p4", "Artist C")
    )

    @Test
    fun `discoverWeekly and dailyMix default to 50 songs`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val nowMs = 1_700_000_000_000L
        // Enough played tracks + search hits to fill a 50-song mix.
        val pool = (1..40).map { track("p$it", "Artist ${it % 4}") }
        val results = mapOf(
            "Artist 0" to (1..40).map { hit("n0_$it", "Artist 0") },
            "Artist 0 songs" to (1..40).map { hit("n0s_$it", "Artist 0") },
            "Artist 1" to (1..40).map { hit("n1_$it", "Artist 1") },
            "Artist 1 songs" to (1..40).map { hit("n1s_$it", "Artist 1") }
        )
        val repo = DiscoveryRepository(tmpDir, { q: String -> results[q].orEmpty() }, null, Json { ignoreUnknownKeys = true }, now = { nowMs })

        val weekly = repo.discoverWeekly(pool)
        val daily = repo.dailyMix(0, pool)

        assertEquals(50, weekly.size)
        assertEquals(50, daily.size)
    }

    @Test
    fun `v1 cache is replaced once so existing installs get 50 song mixes`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val nowMs = 1_700_000_000_000L
        val pool = (1..40).map { track("p$it", "Artist ${it % 4}") }
        val results = mapOf(
            "Artist 0" to (1..40).map { hit("n0_$it", "Artist 0") },
            "Artist 0 songs" to (1..40).map { hit("n0s_$it", "Artist 0") },
            "Artist 1" to (1..40).map { hit("n1_$it", "Artist 1") },
            "Artist 1 songs" to (1..40).map { hit("n1s_$it", "Artist 1") }
        )
        val repo = DiscoveryRepository(tmpDir, { q: String -> results[q].orEmpty() }, null, Json { ignoreUnknownKeys = true }, now = { nowMs })

        // Seed a v1 (10-song) cache document for the current week/day.
        File(tmpDir, "discovery_cache.json").writeText(
            """{"version":1,"dailyDay":"2023-11-14","weeklyEpoch":${Math.floorDiv(Math.floorDiv(nowMs, 86_400_000L), 7L)},"dailyMixes":[[]],"discoverWeekly":[]}"""
        )

        val weekly = repo.discoverWeekly(pool)
        assertEquals(50, weekly.size, "v1 cache must be regenerated at the new size")
        val cacheText = File(tmpDir, "discovery_cache.json").readText()
        assertTrue(cacheText.contains("\"version\":4"))
    }

    @Test
    fun `discoverWeekly caches within a week and regenerates on a new epoch`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        var nowMs = 1_700_000_000_000L
        var calls = 0
        val results = discoveryResults()
        val search: suspend (String) -> List<SearchHit> = { q -> calls++; results[q].orEmpty() }
        val repo = DiscoveryRepository(tmpDir, search, null, Json { ignoreUnknownKeys = true }, now = { nowMs })

        val first = repo.discoverWeekly(playedPool(), limit = 10, preferredArtists = emptyList())
        assertEquals(10, first.size)
        val callsAfterFirst = calls
        assertTrue(callsAfterFirst > 0)

        val second = repo.discoverWeekly(playedPool(), limit = 10, preferredArtists = emptyList())
        assertEquals(first, second, "same week must return the cached list")
        assertEquals(callsAfterFirst, calls, "cached read must not hit search again")

        nowMs += 8 * 86_400_000L // next weekly epoch
        val third = repo.discoverWeekly(playedPool(), limit = 10, preferredArtists = emptyList())
        assertEquals(10, third.size)
        assertTrue(calls > callsAfterFirst, "a new week must regenerate")
    }

    @Test
    fun `dailyMix caches per slot within a day and regenerates on a new day`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        var nowMs = 1_700_000_000_000L
        var calls = 0
        val results = discoveryResults()
        val search: suspend (String) -> List<SearchHit> = { q -> calls++; results[q].orEmpty() }
        val repo = DiscoveryRepository(tmpDir, search, null, Json { ignoreUnknownKeys = true }, now = { nowMs })

        val mix0 = repo.dailyMix(0, playedPool(), limit = 10, preferredArtists = emptyList())
        assertEquals(10, mix0.size)
        assertEquals(6, newCount(mix0))
        assertEquals(4, playedCount(mix0))
        val callsAfterMix0 = calls

        assertEquals(mix0, repo.dailyMix(0, playedPool(), limit = 10, preferredArtists = emptyList()), "same day slot must be cached")
        assertEquals(callsAfterMix0, calls)

        // A different slot is generated independently.
        val mix1 = repo.dailyMix(1, playedPool(), limit = 10, preferredArtists = emptyList())
        assertEquals(10, mix1.size)
        assertTrue(calls > callsAfterMix0, "slot 1 must generate, not reuse slot 0")

        // Slot 0 remains cached after slot 1 is built.
        val callsAfterMix1 = calls
        assertEquals(mix0, repo.dailyMix(0, playedPool(), limit = 10, preferredArtists = emptyList()))
        assertEquals(callsAfterMix1, calls)

        nowMs += 86_400_000L // next day
        val regenerated = repo.dailyMix(0, playedPool(), limit = 10, preferredArtists = emptyList())
        assertEquals(10, regenerated.size)
        assertTrue(calls > callsAfterMix1, "a new day must regenerate the slot")
    }

    @Test
    fun `discovery track maps to a listening history entry`() {
        val t = DiscoveryTrack("id123", "Title", "Artist", "http://thumb", isNew = true)
        val e = t.toEntry()
        assertEquals("id123", e.trackId)
        assertEquals("Title", e.title)
        assertEquals("Artist", e.artist)
        assertEquals("http://thumb", e.thumbnailUrl)
        assertEquals(0L, e.completedMs)
        assertEquals(0L, e.timestamp)
    }

    // --- genre-aware sourcing -------------------------------------------------

    @Test
    fun `newFromTopArtists also searches genres tags hits dedupes and stays bounded`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val results = mapOf(
            "A" to listOf(hit("a1", "A")),
            "A songs" to listOf(hit("a2", "A")),
            "Rock songs" to listOf(hit("g1", "G1"), hit("a1", "A"), hit("v1", "G", type = "Playlist")),
            "Rock music" to listOf(hit("g2", "G2"), hit("seen", "X"))
        )
        val queries = mutableListOf<String>()
        val search: suspend (String) -> List<SearchHit> = { q -> queries += q; results[q].orEmpty() }
        val repo = DiscoveryRepository(tmpDir, search, null, Json { ignoreUnknownKeys = true })

        val out = repo.newFromTopArtists(listOf("A"), emptyList(), setOf("seen"), 10, listOf("Rock"))

        // Genre-query hits lead, artist hits are interleaved, no duplicates/excluded ids.
        assertEquals(listOf("g1", "a1", "g2", "a2"), out.map { it.id })
        assertEquals(listOf<String?>("Rock", null, "Rock", null), out.map { it.genre })
        assertTrue(out.all { it.isNew })
        assertTrue(queries.contains("Rock songs"))
        assertTrue(queries.contains("Rock music"))
        assertTrue(queries.size <= 10, "too many queries: $queries")
    }

    @Test
    fun `newFromTopArtists ranks local-catalog genre matches first`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val results = mapOf(
            "A" to listOf(hit("a1", "A"), hit("a2", "A")),
            "Rock songs" to listOf(hit("g1", "G1")),
            "Rock music" to listOf(hit("g2", "G2"))
        )
        val search: suspend (String) -> List<SearchHit> = { q -> results[q].orEmpty() }
        val repo = DiscoveryRepository(
            tmpDir, search, null, Json { ignoreUnknownKeys = true },
            genreLookup = { title: String, _: String -> if (title == "T-a2") "Rock" else null }
        )

        val out = repo.newFromTopArtists(listOf("A"), emptyList(), setOf("seen"), 10, listOf("Rock"))

        assertEquals("a2", out.first().id)
        assertEquals("Rock", out.first().genre) // artist hit inherits the cached genre
        assertEquals(4, out.size)
    }

    @Test
    fun `newReleases interleaves genre and artist buckets and tags genre hits`() = runBlocking {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val results = mapOf(
            "A" to listOf(hit("a1", "A")),
            "A songs" to listOf(hit("a2", "A")),
            "Rock songs" to listOf(hit("g1", "G1")),
            "Rock music" to listOf(hit("g2", "G2"))
        )
        val search: suspend (String) -> List<SearchHit> = { q -> results[q].orEmpty() }
        val repo = DiscoveryRepository(tmpDir, search, null, Json { ignoreUnknownKeys = true })

        val out = repo.newReleases(listOf("A"), emptyList(), emptySet(), 4, listOf("Rock"))

        assertEquals(listOf("g1", "a1", "g2", "a2"), out.map { it.id })
        assertEquals("Rock", out[0].genre)
        assertEquals(null, out[1].genre)
    }

    // --- genre-diversified mixing --------------------------------------------

    @Test
    fun `mix avoids adjacent same-genre tracks while keeping ratio and determinism`() {
        val newTracks = (1..6).map { i ->
            track("n$i", "N$i", true).copy(genre = if (i % 2 == 0) "Jazz" else "Rock")
        }
        val playedTracks = (1..6).map { i ->
            track("p$i", "P$i", false).copy(genre = if (i % 2 == 0) "Rock" else "Jazz")
        }
        val repo = repo()

        val mixed = repo.mix(newTracks, playedTracks, newPercent = 50, count = 8, seed = 9L)

        assertEquals(8, mixed.size)
        assertEquals(4, newCount(mixed))
        assertEquals(4, playedCount(mixed))
        for (i in 1 until mixed.size) {
            assertFalse(
                mixed[i].genre == mixed[i - 1].genre,
                "adjacent same genre at $i: ${mixed.map { it.genre }}"
            )
        }
        assertEquals(mixed, repo.mix(newTracks, playedTracks, 50, 8, seed = 9L))
    }

    @Test
    fun `topGenresFrom counts catalog genres then appends deduplicated preferences`() {
        val entries = mapOf(
            "k1" to CatalogEntry("Rock", "itunes", 1f, 0L),
            "k2" to CatalogEntry(" rock ", "audio", 1f, 0L),
            "k3" to CatalogEntry("Jazz", "itunes", 1f, 0L),
            "k4" to CatalogEntry("Pop", "manual", 1f, 0L)
        )
        assertEquals(
            listOf("Rock", "Jazz", "Pop", "blues"), // preferred genres keep the user's spelling
            topGenresFrom(entries, listOf("blues", "JAZZ", " Rock "), limit = 5)
        )
        assertEquals(listOf("Rock"), topGenresFrom(entries, listOf("Blues"), limit = 1))
    }

    @Test
    fun `DiscoveryTrack genre defaults to null so older cache entries remain readable`() {
        val old = Json { ignoreUnknownKeys = true }.decodeFromString<DiscoveryTrack>(
            """{"id":"x","title":"T","artist":"A","thumbnailUrl":null,"isNew":true}"""
        )
        assertEquals(null, old.genre)
        assertEquals("x", old.id)
        assertEquals(null, DiscoveryTrack("id", "T", "A", null, true).genre)
    }
}
