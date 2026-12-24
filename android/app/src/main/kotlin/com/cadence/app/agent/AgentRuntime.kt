package com.cadence.app.agent

import android.os.Bundle
import com.cadence.app.CadenceApp
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.CadencePlayerService
import com.cadence.app.playback.PlaybackController
import com.cadence.app.playback.QueuedSong
import com.cadence.app.playback.buildMediaItem
import com.cadence.app.update.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import androidx.media3.session.SessionCommand

/**
 * Executes [AgentCommand]s against the live app.
 *
 * Player / Compose-affecting actions are marshalled to the main thread with a
 * blocking handoff so the HTTP caller gets a synchronous result. Repository
 * reads run on IO. Every action degrades to an [AgentResponse.error] rather than
 * throwing, so a bad command can never take the app down.
 */
object AgentRuntime {

    @Volatile
    private var app: CadenceApp? = null

    @Volatile
    private var controller: PlaybackController? = null

    /** UI callbacks registered by HomeScreen / PlaylistsScreen for stateful actions. */
    @Volatile
    private var ui: AgentUi = AgentUi()

    data class AgentUi(
        val refreshRecommended: (() -> Unit)? = null,
        val playRecommended: (() -> Unit)? = null,
        val playSpeedDial: (() -> Unit)? = null,
        val selectPlaylist: ((String) -> Unit)? = null,
        /** Opens the player as a read-only preview of a song. */
        val openPlayerPreview: ((com.cadence.app.ui.PlayerPreview) -> Unit)? = null
    )

    fun install(app: CadenceApp, controller: PlaybackController) {
        this.app = app
        this.controller = controller
    }

    /**
     * Merges [ui] into the current hooks instead of replacing them.
     *
     * Several screens register hooks (Home for playbacks, Playlists for playlist
     * selection, MainActivity for the player preview); replacing dropped the
     * hooks registered by the screens that were not currently composed.
     */
    fun registerUi(ui: AgentUi) {
        this.ui = this.ui.copy(
            refreshRecommended = ui.refreshRecommended ?: this.ui.refreshRecommended,
            playRecommended = ui.playRecommended ?: this.ui.playRecommended,
            playSpeedDial = ui.playSpeedDial ?: this.ui.playSpeedDial,
            selectPlaylist = ui.selectPlaylist ?: this.ui.selectPlaylist,
            openPlayerPreview = ui.openPlayerPreview ?: this.ui.openPlayerPreview
        )
    }

    /**
     * Clears the hooks that [ui] owns (every non-null field is unset), leaving the
     * other screens' hooks installed. Called from a screen's onDispose so a dead
     * composition is never invoked.
     */
    fun unregisterUi(ui: AgentUi) {
        this.ui = this.ui.copy(
            refreshRecommended = if (ui.refreshRecommended != null) null else this.ui.refreshRecommended,
            playRecommended = if (ui.playRecommended != null) null else this.ui.playRecommended,
            playSpeedDial = if (ui.playSpeedDial != null) null else this.ui.playSpeedDial,
            selectPlaylist = if (ui.selectPlaylist != null) null else this.ui.selectPlaylist,
            openPlayerPreview = if (ui.openPlayerPreview != null) null else this.ui.openPlayerPreview
        )
    }

    fun handle(cmd: AgentCommand): AgentResponse = try {
        when (cmd.action) {
            AgentActions.HELP -> help()
            AgentActions.STATE -> state()
            AgentActions.PLAY_SONG -> playSong(cmd)
            AgentActions.NEXT -> transport { next() }
            AgentActions.PREVIOUS -> transport { previous() }
            AgentActions.RESTART -> transport { seekTo(0L) }
            AgentActions.SEEK -> seek(cmd)
            AgentActions.PAUSE -> transport { pause() }
            AgentActions.RESUME -> transport { play() }
            AgentActions.SELECT_PLAYLIST -> selectPlaylist(cmd)
            AgentActions.READ_PLAYLIST -> readPlaylist(cmd)
            AgentActions.LIST_PLAYLISTS -> listPlaylists()
            AgentActions.PLAY_RECOMMENDED -> uiAction(AgentActions.PLAY_RECOMMENDED, ui.playRecommended)
            AgentActions.PLAY_SPEED_DIAL -> uiAction(AgentActions.PLAY_SPEED_DIAL, ui.playSpeedDial)
            AgentActions.REFRESH_RECOMMENDED -> uiAction(AgentActions.REFRESH_RECOMMENDED, ui.refreshRecommended)
            AgentActions.REMOVE_SONG -> removeSong(cmd)
            AgentActions.LIKE_SONG -> likeSong(cmd)
            AgentActions.MOVE_SONG -> moveSong(cmd)
            AgentActions.HIDE_SONG -> hideSong(cmd)
            AgentActions.LIST_HIDDEN -> listHidden()
            AgentActions.PREVIEW_SONG -> previewSong(cmd)
            AgentActions.CHECK_QUEUE -> checkQueue()
            AgentActions.SEARCH -> search(cmd)
            AgentActions.CHECK_UPDATES -> checkUpdates()
            "ping" -> AgentResponse.success("ping", "ok")
            else -> AgentResponse.error(cmd.action, "unknown action: ${cmd.action}")
        }
    } catch (e: Throwable) {
        AgentResponse.error(cmd.action, "${e.javaClass.simpleName}: ${e.message}")
    }

    // ---- helpers ----

    private fun help() = AgentResponse.success(
        AgentActions.HELP,
        data = mapOf("actions" to AgentActions.ALL.joinToString(","))
    )

    private fun state(): AgentResponse {
        val c = controller ?: return AgentResponse.error(AgentActions.STATE, "player not connected")
        val q = app?.queueRepository?.load()
        return AgentResponse.success(
            AgentActions.STATE,
            data = buildMap {
                put("playing", c.isPlaying.toString())
                put("mediaId", c.currentMediaId.orEmpty())
                put("title", c.currentTitle.orEmpty())
                put("artist", c.currentArtist.orEmpty())
                put("positionMs", c.currentPositionMs.toString())
                put("durationMs", c.durationMs.toString())
                put("queueSize", (q?.second?.size ?: 0).toString())
                put("queueIndex", (q?.first?.index ?: 0).toString())
            }
        )
    }

    /** Runs a transport lambda on the main thread, then reports state. */
    private inline fun transport(crossinline block: PlaybackController.() -> Unit): AgentResponse {
        val c = controller ?: return AgentResponse.error("transport", "player not connected")
        runOnMain { c.block() }
        return AgentResponse.success("transport", "ok", state().data)
    }

    private fun seek(cmd: AgentCommand): AgentResponse {
        val c = controller ?: return AgentResponse.error(AgentActions.SEEK, "player not connected")
        val target = cmd.positionMs ?: cmd.fraction?.let { f ->
            (c.durationMs * f.coerceIn(0.0, 1.0)).toLong()
        }
        if (target == null) return AgentResponse.error(AgentActions.SEEK, "need positionMs or fraction")
        runOnMain { c.seekTo(target) }
        return AgentResponse.success(AgentActions.SEEK, "seek $target", state().data)
    }

    private fun playSong(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.PLAY_SONG, "app unavailable")
        val c = controller ?: return AgentResponse.error(AgentActions.PLAY_SONG, "player not connected")
        val id = cmd.id?.takeIf { it.isNotBlank() }
            ?: return AgentResponse.error(AgentActions.PLAY_SONG, "need id")
        val title = cmd.title ?: id
        runOnMain {
            val item = buildMediaItem(id, title, cmd.artist.orEmpty(), cmd.thumbnailUrl)
            c.controller?.setMediaItems(listOf(item))
            c.controller?.prepare()
            c.controller?.play()
        }
        // Persist the queue too so the queue tab matches what plays.
        runBlocking(Dispatchers.IO) {
            runCatching {
                a.queueRepository.replaceAll(
                    listOf(QueuedSong(id, title, cmd.artist.orEmpty(), 0, null, needsResolution = true)),
                    0, 0L
                )
            }
        }
        return AgentResponse.success(AgentActions.PLAY_SONG, "playing \"$title\"", state().data)
    }

    private fun selectPlaylist(cmd: AgentCommand): AgentResponse {
        val name = cmd.playlist ?: cmd.id ?: cmd.value
        if (name.isNullOrBlank()) {
            return AgentResponse.error(AgentActions.SELECT_PLAYLIST, "need playlist name or id")
        }
        val cb = ui.selectPlaylist
            ?: return AgentResponse.error(AgentActions.SELECT_PLAYLIST, "no playlist UI registered")
        runOnMain { cb(name) }
        return AgentResponse.success(AgentActions.SELECT_PLAYLIST, "selected \"$name\"")
    }

    private fun readPlaylist(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.READ_PLAYLIST, "app unavailable")
        val key = cmd.playlist ?: cmd.id ?: cmd.value
        val playlists = runBlocking(Dispatchers.IO) { runCatching { a.playlistRepository.load() }.getOrDefault(emptyList()) }
        val match = playlists.firstOrNull { it.id == key || it.name.equals(key, ignoreCase = true) }
            ?: return AgentResponse.error(AgentActions.READ_PLAYLIST, "playlist not found: $key")
        return AgentResponse.success(
            AgentActions.READ_PLAYLIST,
            "playlist \"${match.name}\"",
            data = mapOf("id" to match.id, "name" to match.name, "count" to match.songs.size.toString()),
            items = match.songs.map { it.toMap() }
        )
    }

    private fun listPlaylists(): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.LIST_PLAYLISTS, "app unavailable")
        val playlists = runBlocking(Dispatchers.IO) { runCatching { a.playlistRepository.load() }.getOrDefault(emptyList()) }
        return AgentResponse.success(
            AgentActions.LIST_PLAYLISTS,
            "${playlists.size} playlists",
            items = playlists.map { mapOf("id" to it.id, "name" to it.name, "count" to it.songs.size.toString()) }
        )
    }

    private fun uiAction(action: String, cb: (() -> Unit)?): AgentResponse {
        if (cb == null) return AgentResponse.error(action, "UI not ready")
        runOnMain { cb() }
        return AgentResponse.success(action, "ok")
    }

    private fun removeSong(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.REMOVE_SONG, "app unavailable")
        val id = cmd.id ?: return AgentResponse.error(AgentActions.REMOVE_SONG, "need id")
        val c = controller
        // Remove from the player timeline first (source of truth); the service
        // persists the queue, keeping the playhead and playing song in sync.
        val removedInPlayer = if (c != null) runOnMainResult {
            val ctrl = c.controller
            if (ctrl == null) false else {
                val index = (0 until ctrl.mediaItemCount).firstOrNull { i ->
                    ctrl.getMediaItemAt(i).mediaId == id
                }
                if (index == null) false else runCatching { ctrl.removeMediaItem(index) }.isSuccess
            }
        } else false
        if (!removedInPlayer) {
            runBlocking(Dispatchers.IO) { runCatching { a.queueRepository.remove(id) } }
        }
        return AgentResponse.success(AgentActions.REMOVE_SONG, "removed $id", state().data)
    }

    /**
     * Reorders a queued song to [AgentCommand.index] using the player's own
     * `moveMediaItem`, which reorders in place and does NOT interrupt playback.
     * The queue file is then rewritten from the new order.
     */
    private fun moveSong(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.MOVE_SONG, "app unavailable")
        val c = controller ?: return AgentResponse.error(AgentActions.MOVE_SONG, "player not connected")
        val id = cmd.id ?: return AgentResponse.error(AgentActions.MOVE_SONG, "need id")
        val target = cmd.index ?: return AgentResponse.error(AgentActions.MOVE_SONG, "need index")

        val moved = runOnMainResult {
            val ctrl = c.controller ?: return@runOnMainResult false
            val from = (0 until ctrl.mediaItemCount).firstOrNull { ctrl.getMediaItemAt(it).mediaId == id }
            if (from == null || from == target || target !in 0 until ctrl.mediaItemCount) {
                return@runOnMainResult false
            }
            runCatching { ctrl.moveMediaItem(from, target) }.isSuccess
        }
        if (!moved) {
            return AgentResponse.error(AgentActions.MOVE_SONG, "song not in the queue or already at $target")
        }
        // Mirror the new order into the queue file, keeping the playing song's index.
        runBlocking(Dispatchers.IO) {
            runCatching {
                val pair = a.queueRepository.load()
                if (pair != null) {
                    val (state, songs) = pair
                    val from = songs.indexOfFirst { it.id == id }
                    val playingId = songs.getOrNull(state.index)?.id
                    if (from >= 0 && target in songs.indices && from != target) {
                        val reordered = songs.toMutableList()
                        val item = reordered.removeAt(from)
                        reordered.add(target, item)
                        val newIndex = reordered.indexOfFirst { it.id == playingId }
                        a.queueRepository.save(state.copy(index = newIndex.coerceAtLeast(0)), reordered)
                    }
                }
            }
        }
        return AgentResponse.success(AgentActions.MOVE_SONG, "moved $id to $target", state().data)
    }

    /** Ids currently excluded from recommendations (hidden for 3 days). */
    private fun listHidden(): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.LIST_HIDDEN, "app unavailable")
        val ids = runBlocking(Dispatchers.IO) {
            runCatching { a.hiddenSongs.hiddenIds() }.getOrDefault(emptySet())
        }
        return AgentResponse.success(
            AgentActions.LIST_HIDDEN,
            "${ids.size} hidden",
            items = ids.map { mapOf("id" to it) }
        )
    }

    /**
     * Opens the player as a read-only preview of a song: its metadata renders,
     * like/dislike work on it, and **playback is not started or interrupted**.
     */
    private fun previewSong(cmd: AgentCommand): AgentResponse {
        val id = cmd.id?.takeIf { it.isNotBlank() }
            ?: return AgentResponse.error(AgentActions.PREVIEW_SONG, "need id")
        val open = ui.openPlayerPreview
            ?: return AgentResponse.error(AgentActions.PREVIEW_SONG, "player screen not available")
        runOnMain {
            open(
                com.cadence.app.ui.PlayerPreview(
                    id = id,
                    title = cmd.title ?: id,
                    artist = cmd.artist.orEmpty(),
                    source = cmd.value
                )
            )
        }
        return AgentResponse.success(AgentActions.PREVIEW_SONG, "previewing \"${cmd.title ?: id}\"")
    }

    /** Hides a track from recommendations for 3 days (the swipe-left gesture). */
    private fun hideSong(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.HIDE_SONG, "app unavailable")
        val id = cmd.id ?: return AgentResponse.error(AgentActions.HIDE_SONG, "need id")
        runBlocking(Dispatchers.IO) { runCatching { a.hiddenSongs.hide(id) } }
        val stillHidden = runBlocking(Dispatchers.IO) { runCatching { a.hiddenSongs.isHidden(id) }.getOrDefault(false) }
        return AgentResponse.success(
            AgentActions.HIDE_SONG,
            "hidden ${id} for ${com.cadence.app.data.HiddenSongsRepository.HIDE_DAYS} days",
            data = mapOf("hidden" to stillHidden.toString())
        )
    }

    private fun likeSong(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.LIKE_SONG, "app unavailable")
        val c = controller
        val id = cmd.id ?: c?.currentMediaId
        if (id.isNullOrBlank()) return AgentResponse.error(AgentActions.LIKE_SONG, "need id or playing track")
        val title = cmd.title ?: c?.currentTitle ?: id
        val artist = cmd.artist ?: c?.currentArtist.orEmpty()
        val nowLiked = runBlocking(Dispatchers.IO) {
            runCatching { a.likedSongs.toggle(id, title, artist, cmd.thumbnailUrl) }.getOrDefault(false)
        }
        // Keep the notification's like action in sync for the current track.
        if (c != null && id == c.currentMediaId) {
            runOnMain {
                c.controller?.sendCustomCommand(
                    SessionCommand(CadencePlayerService.ACTION_LIKE, Bundle.EMPTY),
                    Bundle.EMPTY
                )
            }
        }
        return AgentResponse.success(AgentActions.LIKE_SONG, "liked=${nowLiked}")
    }

    private fun checkQueue(): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.CHECK_QUEUE, "app unavailable")
        val pair = runBlocking(Dispatchers.IO) { runCatching { a.queueRepository.load() }.getOrNull() }
        if (pair == null) return AgentResponse.success(AgentActions.CHECK_QUEUE, "empty queue")
        return AgentResponse.success(
            AgentActions.CHECK_QUEUE,
            "${pair.second.size} songs",
            data = mapOf("index" to pair.first.index.toString()),
            items = pair.second.mapIndexed { i, s -> s.toMap(i) }
        )
    }

    private fun search(cmd: AgentCommand): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.SEARCH, "app unavailable")
        val query = cmd.query ?: cmd.value
        if (query.isNullOrBlank()) return AgentResponse.error(AgentActions.SEARCH, "need query")
        val hits = runBlocking(Dispatchers.IO) {
            runCatching { a.youtubeSearch.search(query) }.getOrDefault(emptyList())
        }
        // Same rules the Search screen applies, so an agent sees what the user sees.
        val filtered = com.cadence.app.playback.SongFilters.filterAggregators(
            hits,
            getTitle = { it.title },
            getArtist = { it.artist }
        )
        return AgentResponse.success(
            AgentActions.SEARCH,
            "${filtered.size} results",
            items = filtered.map {
                mapOf("id" to it.id, "title" to it.title, "artist" to it.artist, "type" to it.type)
            }
        )
    }

    private fun checkUpdates(): AgentResponse {
        val a = app ?: return AgentResponse.error(AgentActions.CHECK_UPDATES, "app unavailable")
        UpdateChecker.checkNow(a)
        return AgentResponse.success(AgentActions.CHECK_UPDATES, "update check started")
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        runBlocking(Dispatchers.Main.immediate) { block() }
    }

    private inline fun <T> runOnMainResult(crossinline block: () -> T): T =
        runBlocking(Dispatchers.Main.immediate) { block() }

    private fun QueuedSong.toMap(index: Int) = mapOf(
        "index" to index.toString(), "id" to id, "title" to title,
        "artist" to artist, "source" to source, "durationMs" to durationMs.toString()
    )

    private fun PlaylistSong.toMap() = mapOf(
        "id" to id, "title" to title, "artist" to artist,
        "durationMs" to durationMs.toString(), "source" to source
    )
}
