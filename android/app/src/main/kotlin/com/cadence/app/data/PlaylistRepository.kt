package com.cadence.app.data

import com.cadence.app.source.spotify.SpotifyTrack
import java.io.File
import java.util.UUID
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persistent store for user [Playlist]s, written to `playlists.json` inside [dir].
 *
 * Mirrors [com.cadence.app.playback.QueueRepository]: the core logic is pure and
 * JVM-testable by injecting [dir] and [json]. The network/UI layers never touch a
 * stream URL — playlists hold metadata only.
 *
 * Mutating operations ([create], [addSong], [removeSong], [rename], [delete],
 * [importJson]) read-modify-write the backing file and refresh [Playlist.updatedAt].
 * All reads are lenient: a missing or malformed file yields an empty list rather
 * than a throw.
 */
class PlaylistRepository(
    val dir: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {
    private val file: File get() = File(dir, FILE_NAME)

    /** Returns all persisted playlists, in file order. Empty when the file is absent or malformed. */
    fun load(): List<Playlist> {
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString<List<Playlist>>(file.readText())
        } catch (e: Throwable) {
            emptyList()
        }
    }

    /** Persists the supplied list verbatim as the full playlist store. */
    fun save(list: List<Playlist>) {
        dir.mkdirs()
        file.writeText(json.encodeToString<List<Playlist>>(list))
    }

    /** Creates a new playlist with a fresh UUID and current timestamp, dedupes [songs] by id, and persists it. */
    fun create(
        name: String,
        songs: List<PlaylistSong> = emptyList(),
        coverUri: String? = null,
        externalId: String? = null
    ): Playlist {
        val now = System.currentTimeMillis()
        val playlist = Playlist(
            id = UUID.randomUUID().toString(),
            name = name,
            songs = songs.distinctBy { it.id },
            createdAt = now,
            updatedAt = now,
            isOffline = false,
            coverUri = coverUri,
            externalId = externalId
        )
        save(load() + playlist)
        return playlist
    }

    /** Finds a playlist previously imported from an external service by its id. */
    fun findByExternalId(externalId: String): Playlist? =
        load().firstOrNull { it.externalId == externalId }

    /** Import a list of Spotify tracks into a new playlist. */
    fun importSpotify(name: String, tracks: List<PlaylistSong>, coverUrl: String? = null): Playlist {
        val now = System.currentTimeMillis()
        val playlist = Playlist(
            id = UUID.randomUUID().toString(),
            name = name,
            songs = tracks.distinctBy { it.id },
            createdAt = now,
            updatedAt = now,
            isOffline = false,
            coverUri = coverUrl
        )
        save(load() + playlist)
        return playlist
    }

    /**
     * Upsert a Spotify-imported playlist keyed by [externalId]: when a playlist with
     * the same [externalId] already exists its songs/cover/name are replaced in
     * place (no duplicates on re-sync); otherwise a new playlist is created.
     * Spotify tracks are mapped with their artist genres when available.
     */
    fun upsertSpotify(
        name: String,
        externalId: String?,
        tracks: List<SpotifyTrack>,
        coverUrl: String? = null,
        artistGenres: Map<String, String> = emptyMap()
    ): Playlist {
        val songs = spotifySongsToLocal(tracks, artistGenres).distinctBy { it.id }
        val now = System.currentTimeMillis()
        val all = load().toMutableList()
        val idx = externalId?.let { ext -> all.indexOfFirst { it.externalId == ext } } ?: -1
        return if (idx >= 0) {
            val updated = all[idx].copy(
                name = name,
                songs = songs,
                coverUri = coverUrl ?: all[idx].coverUri,
                updatedAt = now
            )
            all[idx] = updated
            save(all)
            updated
        } else {
            val playlist = Playlist(
                id = UUID.randomUUID().toString(),
                name = name,
                songs = songs,
                createdAt = now,
                updatedAt = now,
                isOffline = false,
                coverUri = coverUrl,
                externalId = externalId
            )
            save(all + playlist)
            playlist
        }
    }

    /**
     * Adds [song] to the playlist with [playlistId]. If a song with the same id
     * already exists it is replaced in place (keeps position, guarantees no duplicate ids);
     * otherwise it is appended. No-op when the playlist id is unknown.
     */
    fun addSong(playlistId: String, song: PlaylistSong) {
        val all = load().toMutableList()
        val idx = all.indexOfFirst { it.id == playlistId }
        if (idx < 0) return
        val target = all[idx]
        val songs = target.songs.toMutableList()
        val existing = songs.indexOfFirst { it.id == song.id }
        if (existing >= 0) songs[existing] = song else songs += song
        all[idx] = target.copy(songs = songs, updatedAt = System.currentTimeMillis())
        save(all)
    }

    /** Removes the song with [songId] from the playlist with [playlistId]. No-op when either is absent. */
    fun removeSong(playlistId: String, songId: String) {
        val all = load().toMutableList()
        val idx = all.indexOfFirst { it.id == playlistId }
        if (idx < 0) return
        val target = all[idx]
        val songs = target.songs.filter { it.id != songId }
        if (songs.size == target.songs.size) return
        all[idx] = target.copy(songs = songs, updatedAt = System.currentTimeMillis())
        save(all)
    }

    /** Renames the playlist with [playlistId] to [name]. No-op when the playlist id is unknown. */
    fun rename(playlistId: String, name: String) {
        val all = load().toMutableList()
        val idx = all.indexOfFirst { it.id == playlistId }
        if (idx < 0) return
        all[idx] = all[idx].copy(name = name, updatedAt = System.currentTimeMillis())
        save(all)
    }

    /** Deletes the playlist with [playlistId]. No-op when the playlist id is unknown. */
    fun delete(playlistId: String) {
        val all = load().toMutableList()
        val remaining = all.filter { it.id != playlistId }
        if (remaining.size == all.size) return
        save(remaining)
    }

    /** Serializes the current store to a JSON string suitable for sharing / backup. */
    fun exportJson(): String = json.encodeToString<List<Playlist>>(load())

    /**
     * Parses and merges a [exportJson]-produced (or otherwise valid) JSON [text] into the store.
     *
     * Imported playlists win over existing ones with the same id. Songs are deduped by id.
     * Entries with a blank [PlaylistSong.id] / [Playlist.id] are dropped. The merged store is
     * persisted and returned. Malformed input never throws: it yields an empty list and the
     * on-disk store is left untouched.
     */
    fun importJson(text: String): List<Playlist> {
        val parsed: List<Playlist> = try {
            json.decodeFromString<List<Playlist>>(text)
        } catch (e: Throwable) {
            return emptyList()
        }
        val validated = validate(parsed)
        val byId = LinkedHashMap<String, Playlist>()
        load().forEach { byId[it.id] = it }
        validated.forEach { byId[it.id] = it }
        val merged = byId.values.toList()
        save(merged)
        return merged
    }

    /** Maps Spotify tracks to local PlaylistSong using artist genres for genre assignment. */
    internal fun spotifySongsToLocal(
        tracks: List<SpotifyTrack>,
        artistGenres: Map<String, String>
    ): List<PlaylistSong> {
        return tracks.map { track ->
            // When the API returned an artistId for a track, resolve the artist's
            // primary genre so recommendations/sorting can use it.
            val genre = track.artistId?.let { artistGenres[it] }
            PlaylistSong(
                id = track.id,
                title = track.title,
                artist = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                durationMs = 0,
                localUri = null,
                genre = genre,
                source = "spotify"
            )
        }
    }

    /** Drops playlists with a blank id, dedupes playlist ids and songs, and trims blank song ids. */
    internal fun validate(list: List<Playlist>): List<Playlist> {
        val seen = HashSet<String>()
        val out = ArrayList<Playlist>(list.size)
        for (p in list) {
            if (p.id.isBlank() || !seen.add(p.id)) continue
            val songs = p.songs.filter { it.id.isNotBlank() }.distinctBy { it.id }
            out += p.copy(songs = songs)
        }
        return out
    }

    private companion object {
        const val FILE_NAME = "playlists.json"
    }
}
