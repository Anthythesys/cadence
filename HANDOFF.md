# Cadence — Session Handoff

**Date:** 2026-12-06
**Project:** `/home/bruno/Projects/cadence` (Android music app, Kotlin/Compose/Media3, GPL-3.0, derived from Meld concepts + spotatui DJ features)
**Package:** `com.cadence.app` · session id `cadence` · launcher `.ui.MainActivity`
**Note:** the previous session had **no vision capability** — UI was verified via `uiautomator dump` text/content-desc assertions, `dumpsys media_session`, and logcat, **not screenshots**. The user explicitly asked: *"forget how it's looking for now — focus on making it also agent-friendly."* So agent-friendliness is now a first-class requirement (see §7).

---

## 1. Status at a glance

| Area | State |
|---|---|
| Build | **GREEN**: `:app:assembleDebug :app:testDebugUnitTest` → BUILD SUCCESSFUL (forced `--rerun-tasks` verified 2026-12-06) |
| Unit tests | **48 passing** (see §3) |
| APK install on device | ✅ Success (98 MB) |
| App launch | ✅ No crashes |
| Playback (resolve → play) | ✅ `state=PLAYING(3)` in `dumpsys media_session` |
| 6-tab UI | ✅ All tabs render (verified by UI dump text) |
| As-you-type search | ✅ debounce fires while typing, results shown |
| Play from search result | ✅ switches current media item, position resets |
| Full player screen | ✅ opens from mini-player (both orientations) |
| PlayerScreen landscape layout + rotation survival | ✅ device-verified (all controls in-bounds; PLAYING survives rotation) |
| Download flow | ⬜ **not device-tested** |
| Playlists / History / Queue tabs | ⬜ **not device-tested** |
| Settings (dark mode etc.) | ⬜ **not device-tested** |
| Thumbnails on cards/player | ⬜ parser extracts `thumbnailUrl`, UI has AsyncImage, but no device confirmation; album art missing entirely (§6) |

---

## 2. Environment & commands

```bash
# Full build + tests (the only supported loop)
cd /home/bruno/Projects/cadence/android
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew :app:assembleDebug :app:testDebugUnitTest --no-daemon

# Fast compile-error loop (grep for 'e: ' lines)
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew :app:compileDebugKotlin --no-daemon -q 2>&1 | grep -E '^e: ' | head -80
```
- APK: `android/app/build/outputs/apk/debug/app-debug.apk` (~98 MB)
- SDK `/opt/android-sdk` (root-owned, sudo needed for installs); JDK 17
- ML: `python3 /home/bruno/Projects/cadence/verify.py` (9 checks); venv `~/.cache/cadence-venv` (onnx/onnxruntime/torch)
- Docs: `README.md`, `NOTICE.md`, `LICENSE` (GPL-3.0), `docs/ARCHITECTURE.md`, `docs/BUG_ANALYSIS.md`, `verify.py`
- Git: repo at `/home/bruno/Projects/cadence` (branch `main`, initialized 2026-12-06; baseline commit `d96257b`). No remote configured yet. Build outputs/APKs/.gradle are gitignored.

### Device (IMPORTANT — state was modified)

Device `4009e4` (Redmi Note 8, LineageOS, API 35, **no GMS**). The previous session locked it to portrait:
```bash
adb -s 4009e4 shell settings get system accelerometer_rotation   # = 0  (auto-rotate was DISABLED)
adb -s 4009e4 shell settings get system user_rotation             # = 0  (portrait)
# To restore: adb -s 4009e4 shell settings put system accelerometer_rotation 1
```
Device auto-rotates to `ROTATION_90` (landscape) on its own; portrait is the **primary** target orientation.

**Agent-friendly verification recipes (use these — no vision):**
```bash
adb -s 4009e4 shell "uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml" \
  | tr '>' '>\n' | grep -oE 'text="[^"]+"|content-desc="[^"]+"[^>]*bounds="[^"]+"'   # screen inventory incl. clickable bounds
adb -s 4009e4 shell "dumpsys media_session | grep 'state=PlaybackState'"            # playback state/position
adb -s 4009e4 logcat -d -t 200 | grep -iE 'FATAL|AndroidRuntime'                    # crash check after each action
adb -s 4009e4 shell input tap <x> <y>                                                # tap — use bounds from uiautomator dump
```

---

## 3. Source map & public APIs (trust these — verified by javap/reads)

### Packages / files (36 kt files, tree under `android/app/src/main/kotlin/com/cadence/app/`)
`CadenceApp.kt` · `config/Settings.kt` · `data/{Playlist,PlaylistRepository,DownloadRepository,LyricsRepository}.kt` · `playback/{CadencePlayerService,PlaybackController,QueueRepository,ResilientStreamResolver,StreamBackend,StreamUrlCache}.kt` · `potoken/*` (5 files + `assets/po_token.html`) · `recommend/{ListeningHistory,RankerRunner}.kt` · `source/{AndroidPlayerConfigRepository,LocalMusicSource,YouTubeMusicBackend,YouTubeSearch}.kt` · `ui/{MainActivity,Theme,HomeScreen,LibraryScreen,SearchScreen,SettingsScreen,PlayerScreen,PlaylistsScreen,DownloadsScreen,HistoryScreen}.kt`
Assets: `ranker.onnx` + `manifest.json` (ONNX, d_model=32, n_iter=3, n_tracks=64, max_len=12 — **trained on synthetic data**), `po_token.html`.

### `playback.PlaybackController` (drives all UI; extracted from MainActivity)
```
val connected: Boolean          // live snapshot state, recomposes automatically
val isPlaying: Boolean
val currentTitle: String?
val currentArtist: String?
val currentPositionMs: Long     // auto-ticks every 500 ms while connected
val durationMs: Long
val sleepTimerRemainingMs: Long  // live countdown while a sleep timer runs
val controller: MediaController? // read-only
fun connect(Context) / disconnect()
fun play() / pause() / next() / previous() / seekTo(ms: Long)
fun setSleepTimer(minutes: Int)   // 0 cancels
fun cancelSleepTimer()
```
To queue items directly: `controller.controller?.setMediaItems(listOf(MediaItem)); prepare(); play()`.
**media3 1.5.1 gotchas (javap-verified):** `MediaController.Builder` has **no synchronous `build()`** — only `buildAsync()` → Guava `ListenableFuture`; track connection with `MediaController.Listener` + `Futures.addCallback(future, cb, executor)`. `MediaMetadata.title/artist` are `CharSequence`, `durationMs` is a boxed `Long` (NOT `duration`). `ExoPlayer.Builder.setPauseAtEndOfMediaItems(false)` exists (used for gapless).

### `data` layer
```
PlaylistSong(id, title, artist, thumbnailUrl: String? = null, durationMs: Int = 0, localUri: String? = null)
Playlist(id, name, songs: List<PlaylistSong>, createdAt, updatedAt, isOffline: Boolean = false)
PlaylistRepository(dir, json): load(): List<Playlist>; save(list); create(name, songs=emptyList()): Playlist;
    addSong(playlistId, song); removeSong(playlistId, songId); rename(playlistId, name); delete(playlistId);
    exportJson(): String; importJson(text): List<Playlist>   // never throws
DownloadedSong(id, title, artist, thumbnailUrl, fileName, bytes, downloadedAt)
DownloadRepository(filesDir, indexDir, client, json): load(): List<DownloadedSong>;
    suspend download(song: PlaylistSong, audioUrl: String, headers: Map<String,String>): DownloadedSong?  // caller must resolver.resolve() first; .part temp + rename; never throws
    localPath(id): String?; isDownloaded(id): Boolean; delete(id): Boolean; saveIndex(list)
    // audio files at getExternalFilesDir(Environment.DIRECTORY_MUSIC)/<id>.m4a ; index in filesDir/downloads/
LyricsRepository(): suspend lyrics(title, artist): String?  // LRCLIB, synced else plain else null
```
Use from UI: `CadenceApp.getInstance(context)?.` → `playlistRepository`, `downloadRepository`, `lyricsRepository`.

### `CadenceApp` accessors (instance, NOT companion)
`settingsStore`, `queueRepository`, `history`, `resolver`, `youtubeSearch`, `playlistRepository`, `downloadRepository`, `lyricsRepository`, `rankerRunner`.
- `resolver.resolve(videoId): ResolverResult` — `Success(url, source, expiresAtMillis, headers: Map<String,String>, loudnessDb: Double?)` or `Failure(reason)`
- `youtubeSearch.search(query): List<SearchHit>`; `SearchHit(id, title, artist, thumbnailUrl: String?)`
- `history`: `record(trackId, completedMs)` (**synchronous — call from Dispatchers.IO**), `recent(n): IntArray` (numeric IDs only — useless for YT ids), `recentEntries(n): List<Entry>` (string trackId + timestamp — **use this for the History UI**), `clear()`
- `AppSettings`: `themeMode "system"|"light"|"dark"`, `sleepTimerMinutes`, `gaplessPlayback`, `normalizeVolume`, `lyricsEnabled`, `downloadWifiOnly` + 12 original fields; `SettingsStore.load(prefs)/save(editor, settings)`; prefs file `com.cadence.app.prefs`

### Test inventory (48)
`data/`: PlaylistRepositoryTest 9, DownloadRepositoryTest 6, LyricsRepositoryTest 3 · `playback/`: QueueRepositoryTest 4, ResilientStreamResolverTest 5, StreamUrlCacheTest 5 · `potoken/JavaScriptUtilTest` 6 · `source/SearchParserTest` 10

### Icon policy (STRICT)
Only `androidx.compose.material.icons.filled.*` **core** icons exist. Do **NOT** add `material-icons-extended`.
Core set: About, AccountCircle, Add, ArrowBack, Build, Call, Check, CheckCircle, Clear, Close, Create, Delete, Done, Edit, Email, ExitToApp, Face, Favorite, FavoriteBorder, Home, Info, KeyboardArrowDown/Left/Right/Up, List, LocationOn, Lock, MailOutline, Menu, MoreVert, Notifications, Person, Phone, Place, PlayArrow, Refresh, Search, Send, Settings, Share, ShoppingCart, Star, ThumbUp, Warning. Everything else → text `Button`/`TextButton` or a core substitute (current approach: text "Play"/"Pause" labels).

---

## 4. What was done last session (for context)

- Added Coil 2.6.0 (`io.coil-kt:coil-compose`) to `app/build.gradle.kts`.
- Data layer built: playlists, downloads (OkHttp streaming + `.part` rename + JSON index), lyrics (LRCLIB), `thumbnailUrl` extraction in the search parser, 6 new `AppSettings` fields, `CadenceApp` providers.
- `CadencePlayerService`: listening-history recording on AUTO transition via a `lastMediaItem` pointer (+ `STATE_ENDED`, duplicate-guarded), loudness threading (`Resolution.loudnessDb` → `StreamUrlCache` → `ResolverResult.Success` → `loudnessDbMap` → ReplayGain-lite gain, `TARGET_LUFS = -14.0`, clamp 0.1–1.0), explicit gapless `setPauseAtEndOfMediaItems(false)`.
- `PlaybackController` written + hardened (correct media3 1.5.1 async connect, `CharSequence?.toString()`, sleep timer with live countdown, 500 ms position ticker).
- `ListeningHistory.recentEntries()` / `clear()` added.
- Full UI fixed to green compile (previous parallel agent produced ~237 errors incl. two real syntax errors in `LibraryScreen.kt` and `PlaylistsScreen.kt`); all icon usages replaced with core/text.

---

## 5. Device-verified (4009e4, 2026-12-06)

1. Fresh install + launch → **no crashes** (`logcat` clean of FATAL/AndroidRuntime).
2. Service resumed the persisted queue → `state=PLAYING(3)`, position advances.
3. Bottom nav renders all 6 tabs; top bar refresh/settings actions present.
4. Home shows ranker recommendations ("Model ready", Track #7 Rank #1 …).
5. Search: typed "lofi" → **as-you-type** (350 ms debounce) produced a Results card ("affection / Song" with `+Add`, `Play`, `Download` buttons) with no button press.
6. Tap **Play** on result → mini-player switches to "affection", position resets, `PLAYING(3)` — i.e. InnerTube resolve → ExoPlayer plays.
7. Mini-player play/pause text button + next work; "Open full player" opens `PlayerScreen` (album-art placeholder, title/artist, seek bar, close X visible in both orientations).

---

## 6. Known issues / next steps (ordered)

1. ✅ **DONE (2026-12-06) — PlayerScreen landscape + rotation survival.** Previously: portrait Column had no verticalScroll and fixed 200.dp art, controls fell below the fold; rotation reset the screen. Fixed: orientation-aware layout (portrait = verticalScroll column with aspect-ratio art clamped to 320.dp; landscape = weight() Row, art left / scrollable content right, all controls inside bounds), MainActivity `configChanges` + `rememberSaveable` (showPlayer/selectedTab/themeMode), close button pinned outside the scroll area. Device-verified on 4009e4: landscape title bounds 44px→1316px after follow-up fix (weight-based split + 2-line title), `state=PLAYING(3)` survives rotation, Next/Close taps work, no crashes. Commits: d96257b (baseline) → ddaafec (title fix).
2. ✅ **DONE — see item 1.** Rotation survival was fixed and device-verified in the same change (configChanges + rememberSaveable).
3. **No album art anywhere** — `SearchScreen.playHit` builds `MediaMetadata` with title/artist only (no `setArtworkUri(hit.thumbnailUrl)`); `PlaybackController` exposes only title/artist; `MiniPlayerRow` shows no thumbnail. Fix: set `artworkUri` when building play items, add `currentArtworkUri: String?` to `PlaybackController.syncFrom` (from `item.mediaMetadata.artworkUri`), use it in `PlayerScreen` (Coil `AsyncImage`) and `MiniPlayerRow`.
4. **"Pause" label clips in the mini-player** in narrow widths ("Paus e"). Shorten or give the button a min width.
5. **Untested features to device-test next** (in order): Download from search (tap `Download` → resolver → file at `/sdcard/Android/data/com.cadence.app/files/Music/<id>.m4a` + index) · Downloads tab (list/play/delete) · Playlists tab (create/add/remove/play-all/export-import via clipboard) · History tab (`recentEntries(30)` + clear) · Queue/Library tab (local scan + add-to-playlist dialog) · Settings (dark mode must actually switch the theme; gapless/normalize/lyrics/wifi-only switches; sleep-timer stepper) · Player sleep-timer chips + Lyrics toggle end-to-end.
6. Verify history recording fires after a track completes (auto-advance), and volume normalization path (loudness may be null for many streams — expected).
7. Minor: `README.md`/`docs/ARCHITECTURE.md` should be updated with the new feature set (playlists/downloads/lyrics/theme/player screen) once features are verified.

## 7. NEW requirement: make the app **agent-friendly**

Priority now — UI must be verifiable/drivable without vision:
- Give **every** interactive element a stable, unique `contentDescription` (buttons: "Play track X", not "Play") and/or `Modifier.semantics { contentDescription = … }` + `testTag`.
- Result/track rows should expose their id: e.g. `testTag("track_row:$id")` so an agent can assert/click by id instead of coordinates.
- Missing icons currently render as text — acceptable, but keep labels stable strings.
- Make the player screen reachable in **both** orientations (issue #1) and survive rotation (#2) — an agent rotating the device must not lose state.
- Keep all app state observable through `uiautomator dump` text and `dumpsys media_session` (don't gate info behind canvas-drawn-only widgets).
- Optional: an intents/diagnostics surface (e.g. `adb shell am broadcast` a `com.cadence.app.DUMP_STATE` action that logs queue/downloads/history summaries) so an agent can inspect data-layer state without root.

## 8. Conventions & don'ts

- GPL-3.0 throughout; keep `NOTICE.md` credits for innertubex (GPL-3.0, MetrolistGroup) and Meld-derived code.
- No GMS dependencies (device has none); PoToken via bundled WebView minter.
- `CadenceApp` uses `by lazy {}` everywhere — direct field initializers crash at Application construction.
- Stream URLs are **never** persisted to disk (memory-only `StreamUrlCache`).
- Ktor clients (search + backend) require `ContentNegotiation` on both.
- **material3 `Surface` uses `propagateMinConstraints = true`** — a child of `Surface(Modifier.fillMaxSize())` is coerced to the surface's minimum size, so `Modifier.size(x)` inside it is silently ignored (hit with the album-art placeholder icon: it filled the art circle). Use `Modifier.requiredSize(x)` for children sized inside a fillMax `Surface`.
- Device `4009e4` verification: uiautomator node bounds for content inside a merged-semantics container report the container size, not the child's — measure UI problems by screenshot pixel analysis (screenshot + PIL), not node bounds alone.
- `innertubex-desktop` module is excluded + `packagingOptions { exclude("yt_ejs/yt.solver.core.min.js") }` — keep.
- The project IS a git repo now (branch main). Commit each verified change (build + device check) with a short conventional-style message; never commit build outputs (gitignored).