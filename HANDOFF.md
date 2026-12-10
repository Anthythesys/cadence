# Cadence Android Music App — Handoff

**Date:** 2026-12-10
**Repo:** `/home/bruno/Projects/cadence` (git on `main`)
**Build:** `cd android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk ./gradlew :app:assembleDebug :app:testDebugUnitTest` — **GREEN: 152 unit tests, 0 failures**
**Device:** `adb -s 4009e4` (Xiaomi ginkgo / Redmi Note 8, Android 11). Screenshots in `~/cadence-shots/`.
**App id:** `com.cadence.app` · minSdk 26 · targetSdk 35 · Kotlin 2.x · Compose BOM 2024.12 · media3 1.5.1 · Coil 2.6 · ONNX Runtime

---

## Objective (original)

Polish the Cadence Android app (Kotlin/Compose/media3, package `com.cadence.app`) to production
quality: fix UI/landscape/search bugs, add Home sections, integrate Spotify (free-tier OAuth PKCE),
and add a metadata-aware recommender alongside the existing ONNX model.

**Constraints:** No new dependencies (offline env). Available: Ktor/OkHttp, Coil, media3, ONNX
runtime, kotlinx.serialization, material-icons **core only** (no `Shuffle`/`Repeat` icons — they
are hand-drawn vectors in `PlayerScreen.kt`).

---

## Current state — all green

- Working tree clean; everything verified on device 4009e4 where device-relevant.
- Test suite 152 (pure-JVM JUnit4; no Robolectric/mockito). Newest: `DiscoveryRepositoryTest`,
  `QueueRepositoryTest` (incl. regression assertions), `EntriesForMixTest`, `MetadataRecommenderTest`.
- The app **locks to landscape** (`MainActivity` requests `SCREEN_ORIENTATION_NOSENSOR`) — intended?
  Flagged to the user; no decision yet.

## Architecture map

```
android/app/src/main/kotlin/com/cadence/app/
├── CadenceApp.kt                 # lazy singletons (settings, queue, history, resolver, youtubeSearch,
│                                 #   playlistRepository, downloadRepository, lyricsRepository,
│                                 #   rankerRunner, likedSongs, thumbnailCache, discoveryRepository, spotifyApi)
├── config/                       # AppSettings + SettingsStore (JSON blob in "com.cadence.app.prefs")
├── data/                         # Playlist(+Repository), LyricsRepository, LrclibHit, LrcParser,
│                                 #   LikedSongsRepository, ThumbnailCache, DownloadRepository
├── source/
│   ├── YouTubeSearch.kt          # InnerTube search (anonymous WEB_REMIX); SearchHit(id,title,artist,thumbnailUrl,type)
│   ├── spotify/SpotifyApi.kt     # LRCLIB-style repo; OAuth PKCE (token in prefs, no refresh) — SEE CAVEATS
│   └── SpotifyTrackResolver.kt   # title+artist → YouTube video id (cached)
├── recommend/
│   ├── RankerRunner.kt           # ONNX toy ranker: IntArray slots → topK; n_tracks=64 (scanned from manifest)
│   ├── ListeningHistory.kt       # entries (trackId String, completedMs, title, artist, thumbnailUrl)
│   ├── MetadataRecommender.kt    # pure genre-weight scorer (+ preferred artists/genres boosts)
│   ├── DiscoveryRepository.kt    # NEW songs via YouTubeSearch on top artists; ratio mixes; daily/weekly rotation
│   └── DiscoveryTrack.kt         # DiscoveryTrack(id,title,artist,thumbnailUrl,isNew) → ListeningHistory.Entry
├── playback/
│   ├── CadencePlayerService.kt   # MediaLibraryService; loadQueue (no cold-start autoplay);
│   │                             #   persistTimeline mirrors the live timeline + index (single source of truth);
│   │                             #   attemptAutoQueue 25% new/75% played via DiscoveryRepository
│   ├── PlaybackController.kt     # MediaController wrapper; Compose state incl. currentMediaId, shuffle, repeat,
│   │                             #   sleep timer (setSleepTimer/cancel + live 500ms countdown)
│   ├── QueueRepository.kt        # [QueueState(index,positionMs), songs]; StateFlow `queueState` fed by save/load/clear
│   ├── MediaItems.kt             # THE single buildMediaItem(id,title,artist,artwork,localFile)
│   ├── ResilientStreamResolver / StreamBackend / StreamUrlCache / QueueRepository
├── ui/
│   ├── HomeScreen.kt             # Recommended (60/40 played/new via ranker+discovery), New from your artists,
│   │                             #   Your Playlists & Smart Mixes (Discover Weekly/Daily Mix 1+2/Liked),
│   │                             #   Speed Dial (4×2 grid of 8 random local songs; tap → auto-queue), Recently Played
│   ├── PlayerScreen.kt           # full player + mini player (tap anywhere to expand, no chevron); synced lyrics
│   │                             #   with active-line highlight; ⋮ menu (Sleep timer w/ custom minutes, Queue);
│   │                             #   like heart; shuffle/repeat (hand-drawn icons); previous = restart if >3s
│   ├── SmartMixes.kt             # shared entriesForMix() + mmSs() (mix slices live here now)
│   ├── LibraryScreen.kt          # Queue tab: Now playing / Next up / Played; reorder/remove; portrait-safe rows
│   ├── SearchScreen.kt           # search + add-to-playlist picker; plays persist as the queue
│   ├── PlaylistsScreen.kt        # playlist CRUD, Smart Mixes (discovery-driven), synthetic Downloads + History
│   │                             #   playlists, MixSongsScreen detail w/ play button, sort modes
│   └── SettingsScreen.kt         # model/auto-queue/audio/theme + Listening Preferences (genre chips + artists),
│                                 #   Lyrics toggle (real), Spotify section (Client ID + Sync Now + redirect-URI caption)
└── AndroidManifest.xml           # INTERNET, ACCESS_NETWORK_STATE, media permissions, FGS + media playback,
                                  #   cadence://spotify-callback deep link, main activity launchMode=singleTask
```

## Feature inventory (all device-verified)

- **Player**: tap-anywhere expand, previous-restart>3s rule, like (persisted), shuffle + repeat
  (OFF→ALL→ONE), sleep timer with custom minutes in the ⋮ menu, live countdown, queue shortcut in the menu.
- **Lyrics**: LRCLIB fetch (correct host `lrclib.net`), best-hit selection, in-memory cache,
  LRC parser, synced display with active-line highlight driven by the 500 ms position ticker,
  settings toggle, distinct loading/empty/error+retry states.
- **Queue**: live-playlist persistence (the player timeline is the truth; `QueueState.items` was
  removed as a vestigial duplicate), observable `StateFlow` (tab re-renders on track change),
  reorder/remove/clear-stops-playback, auto-queue (lookahead, converges, 25% new / 75% played).
- **Discovery**: new songs from top-artist YouTube searches (blank/seen-id filtered, deduped),
  ratio mixes (queue 25/75, dailies 50/50, Discover Weekly 75/25, Recommended 40/60), daily/weekly
  rotation caches, "New from your artists" feed, preferred artists/genres applied.
- **Home**: model-driven Recommended (real playable tracks, ONNX-led ordering with pool fill),
  4×2 Speed Dial grid with preference/artist-diversified auto-queue + offline downloads-only fallback,
  playable covers everywhere (explicit URL → ThumbnailCache → derivable `i.ytimg.com/vi/<id>/hqdefault.jpg`).
- **Playlists page**: CRUD, sort (Default/Genre/Artist), synthetic **Downloads** and **History**
  playlists, Smart Mixes open detail screens with a prominent play button, nav = Home/Queue/Search/Playlists.
- **Spotify**: OAuth PKCE works (client ID + connect + deep link + token stored; warm-start callback
  handled via `onNewIntent`); Sync Now button gates on token. **Library sync is blocked** (see caveats).

## Caveats & limitations (the honest list)

1. **Spotify API is blocked account-side**: every Spotify endpoint returns
   `403 "Active premium subscription required for the owner of the app"`. This is Spotify policy for
   apps owned by non-Premium accounts — not scopes, not token expiry (a 403, not 401).
   All `SpotifyApi` calls therefore return `emptyList()`, which the UI cannot distinguish from an
   empty library. Liked-songs/playlist sync and genre data from Spotify are unavailable until the
   owner account has Premium.
2. **No token refresh**: PKCE gives a 1-hour access token with no refresh token; reconnect is the
   only recovery path.
3. **"New" discovery = unseen-by-you, not release-fresh**: `YouTubeSearch` has no date/release filter,
   so discovery searches your top artists and returns the latest *by relevance*. True release tracking
   is impossible without a metadata API (see #1).
4. **Genre similarity is effectively unavailable**: genre weights exist in `MetadataRecommender` but
   only Spotify tracks carry genres (blocked per #1), so discovery is **artist-anchored**; local songs
   have no genre metadata. Preferred-genre chips still apply where genres exist.
5. **The ONNX ranker is a toy model over a 64-slot synthetic pool** with no id→title catalog.
   Recommendations are model-*led* (hash-slot mapping over the real history/playlist pool) with a
   pool-backed fill so real tracks always appear; a real catalog would need retraining/shipping a
   mapping asset.
6. **App is locked to landscape** (`SCREEN_ORIENTATION_NOSENSOR` in MainActivity). Some layouts are
   portrait-tested (queue rows), but landscape is the shipped orientation.
7. **adb scroll quirks (testing, not product)**: synthesized swipes must stay in-bounds for the current
   rotation (landscape: `1170 780 → 1170 560`). `uiautomator dump` can double-register and emit a
   spurious `FATAL EXCEPTION` from pid ≠ the app — when triaging crashes, filter by pid.
8. **Data hygiene**: legacy `listening_history.json` may contain rows with empty `trackId` (from plays
   before mediaId was set) — they are now skipped everywhere (enqueue/load/record/mixes), but old rows
   remain on disk.
9. **Stream resolution depends on the InnerTube player endpoint**: transient `Source error /
   network` failures occur when that backend hiccups (observed twice); retries/auto-skip handle it,
   and a wedged session clears on relaunch.
10. **media3-ui was removed** (zero references); notification uses `DefaultMediaNotificationProvider`
    from media3-session. Don't re-add PlayerView-style code.

## Known issues / follow-ups

- Verify rotation crossover: daily mixes should change at local midnight, Discover Weekly at week
  boundary (code-tested; on-device observation needs a date change or `force=true`).
- File splits still pending from the code-health scan: `PlaylistsScreen.kt` (~1.7k lines),
  `HomeScreen.kt` (~1.2k), `PlayerScreen.kt`, `SettingsScreen.kt`, `LibraryScreen.kt`, `SearchScreen.kt`.
- Test gaps (pure logic, no tests yet): `Artwork`, `ThumbnailCache`, `trackIdToSlot`, auto-queue
  scoring helpers, `pickSpeedDialTiles`.
- Spotify: add refresh-token flow + surface Spotify's real error message (HTTP code/body) instead of
  "no content found" if the account situation changes.

## Resume instructions

1. Build command above; expect GREEN 152.
2. Device install: `adb -s 4009e4 install -r android/app/build/outputs/apk/debug/app-debug.apk`.
3. When changing queue code: the player timeline is the source of truth; persist via
   `QueueRepository.save()` (feeds the StateFlow) and keep `replaceAll(...)` lists identical (order +
   blank-id filtering) to the MediaItems set on the player.
4. When changing discovery: keep ratios in `DiscoveryRepository.mix()`; rotation stamps live in
   `filesDir/discovery_cache.json`.
5. Keep MediaController calls on the main thread; keep repository/network IO off it; keep
   `items(...)` lazy keys as Strings in every branch (a Unit key crashed this app before).