# Cadence Android Music App — Handoff for Next Agent

**Date:** 2026-12-07  
**Repo:** `/home/bruno/Projects/cadence` (git on `main`, HEAD ≈ `6f2f914` + local fixes)  
**Build:** `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk ./gradlew :app:assembleDebug :app:testDebugUnitTest` — **GREEN** (58+ tests pass)  
**Device:** `adb -s 4009e4` (physical device, screenshots in `~/cadence-shots/`)

---

## Objective (Original)

Polish the Cadence Android music app (Kotlin/Compose/media3, package `com.cadence.app`) to production quality:
- Fix UI/landscape/search bugs
- Add Home sections (smart mixes, Speed Dial, Recently Played, playable covers)
- Integrate Spotify (free-tier OAuth PKCE) with liked songs/playlists synced into local playlist system
- Add metadata-aware recommender alongside existing ONNX model

**Constraints:** No new dependencies (offline env); existing only: Ktor/OkHttp+ContentNegotiation, Coil, media3, ONNX runtime, kotlinx.serialization, material-icons core.

---

## Completed ✅

| Area | Details |
|------|---------|
| **Landscape/rotation/artwork** | Rotation fixes, album art, title truncation, play/pause label, placeholder-icon/background fixes |
| **Download/queue/history** | Download progress + error surfacing, playlist fixes, history titles, queue play/remove |
| **Settings/sleep/lyrics** | Settings reachable/dark-mode, sleep-timer countdown, lyrics toggle |
| **Search** | Result type filters, enhanced playlist search, playlist browsing/play |
| **Home sections (v1)** | Smart mixes, Speed Dial, Recently Played, playable tiles with covers |
| **Home perf + real art** | Stable `LazyColumn` keys, precomputed tile colors, bounded Coil images, real thumbnails (`Entry.thumbnailUrl`, `Playlist.coverUri`, first song art) — **no more icon placeholders** |
| **ListeningHistory** | `Entry.thumbnailUrl` added; `record()` accepts artworkUri |
| **CadencePlayerService** | `recordHistory` passes `mediaMetadata.artworkUri?.toString()` |
| **Git** | Repo initialized on `main`, ~20 clean commits |

---

## In Progress / Partially Done 🔄

### 1. Spotify OAuth + Sync (non-Home half) — **compile-clean, needs device verification**

**Files modified:**
- `config/Settings.kt` — `spotifyClientId`, `spotifyAccessToken` in `AppSettings`
- `ui/SettingsScreen.kt` — Spotify section: Client ID field + "Connect Spotify" button → launches PKCE flow
- `AndroidManifest.xml` — `cadence://spotify-callback` deep link intent-filter
- `ui/MainActivity.kt` — `handleSpotifyCallback()` + `exchangeSpotifyCode()` (PKCE token exchange via OkHttp)
- `source/spotify/SpotifyApi.kt` — Ktor client: `likedTracks(token)`, `playlists(token)`, `playlistTracks(token, id)`, `artistGenres(token, ids)`
- `data/Playlist.kt` — `genre: String?`, `source: String = "youtube"` added to `PlaylistSong`
- `data/PlaylistRepository.kt` — `importSpotify()` entry point (creates local playlists from Spotify tracks)
- `CadenceApp.kt` — `spotifyApi` lazy accessor

**What works:** Build passes. OAuth button appears in Settings. Deep link registered.

**What needs verification on device:**
- Enter a real Spotify Client ID (free tier) → "Connect Spotify" → browser PKCE → callback → token stored
- `PlaylistRepository.importSpotify()` creates local playlists with `source="spotify"` and `genre` filled
- Liked songs imported as a special playlist

### 2. Ranker / Recommender Mapping — **done (analysis complete)**

**Key finding in `RankerRunner.kt`:**
- Model input: `int64 track_ids` (maxLen=12), `n_tracks=64`
- Output: logits `(1, L, 64)` → `topK(intArray, k)` returns raw track IDs
- **Genre/author NOT a model input** — would require retraining
- `ListeningHistory.recent()` keeps only numeric `trackIds`

---

## Blocked / Next Phase 📋

### Phase 3: Spotify Sync UI + YouTube-on-Play Resolver + Metadata Recommender

| Task | Owner | Notes |
|------|-------|-------|
| **Sync UI** | Next agent | Settings: "Sync Now" button → calls `PlaylistRepository.importSpotify()` → shows progress, creates playlists with covers |
| **YouTube resolver** | Next agent | On play: if `PlaylistSong.source=="spotify"`, resolve via `YouTubeSearch` (title+artist) → play YouTube stream |
| **Genre/artist sorting** | Next agent | Sort playlist songs by `genre` then `artist` (new fields on `PlaylistSong`) |
| **Metadata-aware recommender** | Next agent | New component alongside ONNX: uses `artistGenres` + listening history → recommends by genre similarity; tile in Home "Smart Mixes" |
| **HomeScreen integration** | Next agent | Show Spotify-sourced playlists in Home (covers from `Playlist.coverUri`), respect `source` field |

---

## Key Files to Touch Next

```
/home/bruno/Projects/cadence/android/app/src/main/kotlin/com/cadence/app/
├── ui/
│   ├── SettingsScreen.kt          # Add "Sync Now" button, progress UI
│   ├── HomeScreen.kt              # Show Spotify playlists, metadata recommender tile
│   └── MainActivity.kt            # (done)
├── config/
│   └── Settings.kt                # (done)
├── data/
│   ├── Playlist.kt                # (done: genre, source)
│   └── PlaylistRepository.kt      # importSpotify() done; add sync progress callback
├── source/
│   ├── spotify/
│   │   └── SpotifyApi.kt          # (done)
│   └── YouTubeSearch.kt           # Add resolveSpotifyTrack(title, artist) → YouTube videoId
├── playback/
│   └── CadencePlayerService.kt    # On play: if source=="spotify", resolve first
└── recommend/
    ├── RankerRunner.kt            # Keep as-is (ONNX toy model)
    ├── ListeningHistory.kt        # (done: thumbnailUrl)
    └── MetadataRecommender.kt     # NEW: genre-based recommender
```

---

## Device Verification Checklist (run after each change)

```bash
# Build & install
cd /home/bruno/Projects/cadence/android
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk ./gradlew :app:assembleDebug --no-daemon
adb -s 4009e4 install -r app/build/outputs/apk/debug/app-debug.apk

# Launch & screenshot Home
adb -s 4009e4 shell am force-stop com.cadence.app
adb -s 4009e4 shell monkey -p com.cadence.app -c android.intent.category.LAUNCHER 1
sleep 8
adb -s 4009e4 shell screencap -p /sdcard/home.png && adb -s 4009e4 pull /sdcard/home.png ~/cadence-shots/home.png

# Open Settings → verify Spotify section
adb -s 4009e4 shell input tap 2263 165  # (approx settings gear; adjust via uiautomator dump)
sleep 3
adb -s 4009e4 shell screencap -p /sdcard/settings.png && adb -s 4009e4 pull /sdcard/settings.png ~/cadence-shots/settings.png
```

---

## Known Issues / Gotchas

| Issue | Location | Workaround |
|-------|----------|------------|
| Spotify free tier: no `refresh_token` on PKCE? | `MainActivity.exchangeSpotifyCode` | Current code stores `access_token` only; may expire in 1h — add refresh logic later |
| `YouTubeSearch` resolve not yet implemented | `YouTubeSearch.kt` | Need `searchTrack(title, artist)` → `videoId` |
| ONNX model expects numeric IDs only | `RankerRunner.kt` | Metadata recommender must be separate (new class) |
| Deep link `cadence://spotify-callback` needs app installed | `AndroidManifest.xml` | Works on device; emulator needs intent filter test |

---

## Git Status

```bash
cd /home/bruno/Projects/cadence
git status --short
# Expect: modified files only (no untracked), clean working tree after commits
```

**Suggested commit messages for next agent:**
- `feat(spotify): OAuth PKCE flow, token storage, Settings connect button`
- `feat(spotify): SpotifyApi client (liked tracks, playlists, artist genres)`
- `feat(data): PlaylistSong.genre + source; PlaylistRepository.importSpotify`
- `perf(home): stable keys, precomputed colors, real thumbnails, no placeholders`
- `fix: HomeScreen rememberSmartMixColors syntax; SettingsScreen imports; MainActivity oauth`

---

## Resume Instructions for Next Agent

1. **Verify current build:** Run the build command above — should be green.
2. **Device-check Home:** Open app, confirm real album art on Home tiles (no colored squares with icons).
3. **Device-check Settings:** Open Settings → scroll to Spotify section → enter a real Client ID (get from https://developer.spotify.com/dashboard) → tap Connect → complete browser flow → return to app → toast "Spotify connected".
4. **Implement Sync UI:** Add "Sync Now" button in Settings → call `PlaylistRepository.importSpotify()` with progress callback → show snackbar/toast on completion.
5. **Implement YouTube resolver:** In `YouTubeSearch.kt`, add `suspend fun resolveSpotifyTrack(title, artist): String?` returning `videoId`.
6. **Wire playback:** In `CadencePlayerService`, when next song has `source=="spotify"`, call resolver → play YouTube stream.
7. **Add MetadataRecommender:** New class using `SpotifyApi.artistGenres` + `ListeningHistory` → genre-similar recommendations → tile in Home "Smart Mixes".
8. **Commit & push:** Clean commits, all tests green.

---

## Screenshots Directory

```
~/cadence-shots/
├── home.png              # Home screen with real art
├── settings.png          # Settings with Spotify section
├── spotify_settings.png  # (existing from earlier)
└── (add more as you verify)
```

---

**Last verified:** 2026-12-07 — Build + unit tests pass. Home art + Settings Spotify section visible on device. OAuth flow code complete but untested with real credentials.