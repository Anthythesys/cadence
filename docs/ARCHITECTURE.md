# ARCHITECTURE — cadence

## Overview

cadence is a clean-room Android client for YouTube Music that combines resilient stream resolution with an on-device transformer-based next-track ranking engine. It is **not** a fork of any existing application; it re-implements its architecture from first principles while drawing inspiration from upstream designs documented in the Attribution section below.

## Goals

1. **Resilient playback** — resolve and play YouTube Music tracks despite YouTube's bot-detection (PoToken, visitor-data, client token rotation) by detecting `StreamResolveException` early and refreshing credentials before giving up or auto-skipping.
2. **AI-driven queue continuation** — rank candidate next-tracks from listening history using a tiny transformer model (~15–51 k params), consuming an ONNX artifact at runtime.
3. **Local-file support** — fall back to device-local audio when the source flag requests it.
4. **Full user control** — in-app Settings screen (model weights, playback & queue, stream-cache TTL, audio quality, sleep timer, System/Light/Dark theme with live switching, gapless/normalize/lyrics/wifi-only switches).
5. **GPL-3.0 compliance** — the entire app is distributed as free software under GPL-3.0.

## Stack

| Layer | Technology |
|---|---|
| UI | Kotlin, Jetpack Compose (Material 3) |
| Media Engine | AndroidX Media3 1.5.1 (`ExoPlayer` + `ResolvingDataSource` over `DefaultHttpDataSource`) |
| Stream Resolution | Custom backend wrapping `innertubex::InnerTubeExtractor.extract()` (v0.5.2, JitPack, GPL-3.0), no GMS |
| PoToken | Bundled WebView minter (`potoken/`) — BotGuard challenge solved in-app |
| Persistence | Plain JSON files + `SharedPreferences` (`com.cadence.app.prefs`) — **never stores playable URLs** |
| Ranking Model | Python-trained transformer → exported to ONNX (`artifacts/ranker.onnx`) → consumed via ONNX Runtime Mobile on Android |
| Configuration | `AppSettings` data class persisted as JSON in `SharedPreferences` via `SettingsStore` (`config/Settings.kt`) |
| Images | Coil 2.6.0 (album art from `MediaMetadata.artworkUri`) |
| CI / Build | Gradle 8.11.1 wrapper; JDK 17 + Android SDK 35 (verified on the build machine, see Build Prerequisites) |

## Component Diagram (textual)

```
┌──────────────────────────────────────────────────────────────┐
│  MainActivity  (Compose UI, 6 bottom-nav tabs + gear)        │
│  ┌────────┬────────┬────────┬──────────┬──────────┬────────┐ │
│  │  Home  │  Queue │ Search │Playlists │Downloads │History │ │
│  └────────┴────────┴────────┴──────────┴──────────┴────────┘ │
│  ┌──────────────────────────┐  ┌───────────────────────────┐ │
│  │ PlayerScreen             │  │ SettingsScreen (top-bar   │ │
│  │  mini-player → full,     │  │  gear): model knobs,      │ │
│  │  portrait + landscape,   │  │  playback/queue, cache    │ │
│  │  sleep timer (countdown),│  │  TTL, lookahead, sleep    │ │
│  │  lyrics toggle (LRCLIB), │  │  timer, theme (live),     │ │
│  │  album art (Coil)        │  │  audio quality, switches  │ │
│  └─────────────┬────────────┘  └─────────────┬─────────────┘ │
│                │                             │               │
│                ▼                             ▼               │
│  ┌──────────────────────────────────────────────────────────┐ │
│  │ CadencePlayerService (media3 MediaLibraryService, 1.5.1) │ │
│  │  ┌──────────────┐  ┌──────────────────────────────────┐  │ │
│  │  │ Resilient     │  │ RankerRunner                     │  │ │
│  │  │ StreamResolver│  │  · load artifacts/ranker.onnx    │  │ │
│  │  │  app://<id> → │  │  · ONNX Runtime Mobile           │  │ │
│  │  │  refresh+retry│  └────────────────┬───────────────┘  │ │
│  │  └──────┬───────┘                     │                 │ │
│  │  ┌──────▼───────────────────────┐  ┌──▼───────────────┐ │ │
│  │  │ StreamBackend                │  │ ListeningHistory │ │ │
│  │  │  · YouTubeMusicBackend       │  │  trackId/title/  │ │ │
│  │  │    (innertubex + PoToken     │  │  artist/         │ │ │
│  │  │     WebView minter)          │  │  timestamp       │ │ │
│  │  │  · LocalMusicSource          │  └──────────────────┘ │ │
│  │  └──────────────────────────────┘                        │ │
│  │  ┌──────────────────┐  ┌──────────────────────────────┐  │ │
│  │  │ StreamUrlCache   │  │ PlaybackController           │  │ │
│  │  │ (memory-only TTL │  │  shared UI state: track,     │  │ │
│  │  │  ⚠ NO URL on     │  │  currentArtworkUri, sleep    │  │ │
│  │  │  disk, ever)     │  │  timer countdown             │  │ │
│  │  └──────────────────┘  └──────────────────────────────┘  │ │
│  └──────────────────────────────────────────────────────────┘ │
│  Data layer (JSON + SharedPreferences, com.cadence.app.prefs):
│  QueueRepository · PlaylistRepository (clipboard export/import)
│  DownloadRepository (OkHttp + .part rename) · LyricsRepository
│  (LRCLIB) · SettingsStore (AppSettings)
└──────────────────────────────────────────────────────────────┘
```

## Module / File Map

35 Kotlin files under `android/app/src/main/kotlin/com/cadence/app/`:

| Package | Files | Responsibility |
|---|---|---|
| — | `CadenceApp.kt` | `Application` subclass; lazy singletons (incl. `SettingsStore`) |
| `config/` | `Settings.kt` | `AppSettings` data class + `SettingsStore` (JSON in `SharedPreferences`) |
| `data/` | `Playlist.kt`, `PlaylistRepository.kt`, `DownloadRepository.kt`, `LyricsRepository.kt` | Playlists (JSON, clipboard export/import); offline downloads (OkHttp streaming, `.part` → rename, JSON index, live progress); lyrics (LRCLIB) |
| `playback/` | `CadencePlayerService.kt`, `PlaybackController.kt`, `ResilientStreamResolver.kt`, `StreamBackend.kt`, `StreamUrlCache.kt`, `QueueRepository.kt` | media3 session + history recording + normalization/gapless; shared UI state; the stall fix; backend abstraction; memory-only URL cache; queue persistence |
| `potoken/` | `CadenceTokenProvider.kt`, `PoTokenGenerator.kt`, `PoTokenWebView.kt`, `PoTokenResult.kt`, `PoTokenException.kt`, `JavaScriptUtil.kt` | Bundled WebView PoToken (BotGuard) minter — no GMS |
| `recommend/` | `RankerRunner.kt`, `ListeningHistory.kt` | ONNX ranker; history entries (trackId/title/artist/timestamp) |
| `source/` | `YouTubeMusicBackend.kt`, `YouTubeSearch.kt`, `LocalMusicSource.kt`, `AndroidPlayerConfigRepository.kt` | innertubex extraction; as-you-type search; MediaStore scan; remote player-config with embedded fallback |
| `ui/` | `MainActivity.kt`, `HomeScreen.kt`, `SearchScreen.kt`, `PlaylistsScreen.kt`, `DownloadsScreen.kt`, `HistoryScreen.kt`, `LibraryScreen.kt`, `PlayerScreen.kt`, `SettingsScreen.kt`, `Theme.kt` | 6 bottom-nav tabs (Home / Queue / Search / Playlists / Downloads / History), full player, settings, live theme switching |
| `util/` | `Result.kt` | Result helpers |

## Data Flow — Search → Resolve → Play

```
Search tab: keystrokes (debounced)
  │
  ▼
YouTubeSearch (InnerTube via innertubex, anonymous, PoToken from WebView minter)
  │
  ▼
Result list (user taps a track)
  │
  ▼
Track added to queue as MediaItem("app://<id>")   ← never a URL
  │
  ▼
CadencePlayerService (media3 session, MediaLibraryService)
  │
  ├─► onPlaybackStateChanged / auto-transition / ENDED
  │        └─► ListeningHistory.record(trackId, title, artist, timestamp)
  │
  ├─► ResolvingDataSource → ResilientStreamResolver.resolve("app://<id>")
  │       │
  │       ├─► StreamUrlCache.get(<id>) ──hit──► use cached URL (memory only)
  │       │                                          │
  │       │                                         miss
  │       │                                          │
  │       ▼                                          ▼
  │       ├─► inner StreamBackend.fetch(<id>)
  │       │       │
  │       │       ├─ success ──► cache URL (TTL, default 600 s); return to caller
  │       │       │
  │       │       └─ StreamResolveException
  │       │              │
  │       │              ├─► clear cached failure state
  │       │              ├─► refresh credentials (PoToken / visitor data)
  │       │              ├─► fetch(<id>, new_nonce)   ← retry once
  │       │              │       │
  │       │              │       ├─ success ──► same path
  │       │              │       └─ failure ──► cache negative (TTL 300 s)
  │       │              │
  │       │              └─► return Failure(reason)
  │       │                     │
  │       │                     ├─► mapped to PlaybackException
  │       │                     └─► only then skipOnError() (if configured)
  │       │
  │       └─► stream headers passed through to ExoPlayer (DefaultHttpDataSource)
  │
  ▼
ExoPlayer.setDataSource(fresh URL)  — ReplayGain-lite normalization + gapless
  │
  ▼
PlaybackController → shared UI state (track, currentArtworkUri, sleep-timer
countdown) → mini-player / PlayerScreen / lock-screen metadata
```

## Data Flow — Download Pipeline (with live progress)

```
User picks a track → DownloadRepository.download(track)
  │
  ├─► resolve stream URL (same ResilientStreamResolver path; NOT persisted)
  ├─► OkHttp streaming download to <file>.part, reporting live progress
  │        (bytes / total → percentage, surfaced in DownloadsScreen)
  ├─► on completion: rename <file>.part → final filename
  └─► index entry written to the JSON download index
```

## Data Flow — Playlists & Queue Persistence

```
Queue tab / "Add to playlist"
  │
  ├─► QueueRepository        — queue order as JSON (metadata only, no URLs)
  ├─► PlaylistRepository     — playlists as JSON files
  │        · export/import via the clipboard (copy playlist JSON out, paste back in)
  └─► DownloadRepository     — JSON index of downloaded files
All JSON/prefs live under the app data dir; settings persist in
SharedPreferences file com.cadence.app.prefs (key: AppSettings JSON).
```

## Data Flow — Generating a Recommendation

```
ListenSession ends or user opens "Up Next" panel
  │
  ▼
ListeningHistory.snapshot()  ← last N played tracks + their embeddings
  │
  ▼
RankerRunner.rankingCandidates(candidates, history)
  │
  ├─► ONNX Runtime Mobile loads artifacts/ranker.onnx (lazy, once)
  ├─► Embed candidates + history into track-ID vectors
  ├─► Run model forward-pass (looped transformer block, K iterations)
  └─► Mean readout over passes → ranked list
         │
         ▼
   Insert top-ranked track(s) into QueueRepository (metadata only; no URLs)
```

## Customization Knobs (in-app Settings screen)

Settings are opened from the top-bar gear (previously an unreachable dead screen) and are
backed by the `AppSettings` data class, persisted as JSON in the `SharedPreferences` file
`com.cadence.app.prefs` via `SettingsStore`. All knobs take effect at runtime without
restarting the app; the theme switch applies live.

| Group | Knobs | Notes |
|---|---|---|
| Model | temperature, novelty, freshness, diversity weights | fed to the ONNX ranker |
| Playback & queue | queue behaviour, queue lookahead | shared via `PlaybackController` |
| Streaming | stream-cache TTL, audio quality, wifi-only switch | TTL bounds the memory-only `StreamUrlCache` |
| Player | sleep timer minutes, gapless switch, normalize switch, lyrics switch | sleep timer shows a live countdown in PlayerScreen |
| Appearance | theme (System / Light / Dark) | live switching, persisted |

## How the Model Artifact Is Produced and Consumed

### Production (`ml/`)

1. Training script `ml/train.py` iterates on a small corpus of sequential-listen events.
2. The model (`ml/cadence_rec/model.py`) implements the looped TinyTRM block described in ai-dev/tiny_trm:
   - One shared transformer block iterated K times (depth = iteration count)
   - `SparseLoRA` projections on every linear layer: frozen ternary weight matrix in {-0.25, +0.20, +1.00} at ~50 % density, plus trainable rank-4 A/B adapters
   - Memory-only recurrence: `m_k = alpha * m_{k-1} + (1 - alpha) * h_k` with learned per-channel α (init 0.7)
   - `IterGate(m, e_k)` produces four tanh gains for the FFN
   - `qk_norm`: unit-RMS per head + learned per-head scale prevents one-hot softmax collapse
   - `stream_norm`: layer-norm on the final hidden state prevents norm blow-up
   - Mean readout over all K passes as the scalar track preference score
3. At d=32 ≈ 15 k parameters; at d=64 ≈ 51 k parameters.
4. Export: `ml/cadence_rec/export_onnx.py` produces `artifacts/ranker.onnx` (single-input single-output; expects concatenated float32 vector of shape `[1, input_dim]`).

### Consumption (`android/app/src/main/kotlin/com/cadence/app/recommend/RankerRunner.kt`)

1. `RankerRunner` lazily loads `ranker.onnx` into an `OrtSession` on first call.
2. Embedding vectors are built from `ListeningHistory` (track-ID hashing, positional encoding).
3. Results are returned as a `List<Pair<TrackId, Float>>` sorted descending by score.
4. If ONNX Runtime is unavailable (ABI mismatch), ranking falls back to chronological history order with a warning log.

## Source Abstraction

Two concrete implementations feed the resolver:

- `YouTubeMusicBackend`: wraps `InnerTubeExtractor.extract()` and extracts the `.url` field from the first playable format in the response manifest. Handles PoToken / visitor-data via the injected `CredentialRefresher`.
- `LocalMusicSource`: resolves a file path from a virtual `video_id` (prefixed `file://`) and returns an `OkHttpDataSource.Factory` pointing at the local URI. Bypasses all caching and credential logic.

Both implement the common `StreamBackend` protocol (see `policy/resolver.py` for the Python mirror).

## Persistence Rules

The following rules are enforced by the data-access layer (JSON files + `SharedPreferences`,
no Room):

| Repository / store | Stored Fields | Never Stores |
|---|---|---|
| `QueueRepository` | track IDs, titles, durations, artists (queue order as JSON) | Stream URLs |
| `PlaylistRepository` | playlist names, track lists (JSON; export/import via clipboard) | Stream URLs |
| `DownloadRepository` | JSON index: file names, track metadata, sizes | Resolved stream URLs |
| `LyricsRepository` | fetched lyrics from LRCLIB | Any YouTube resource |
| `ListeningHistory` | entries: `trackId`, `title`, `artist`, `timestamp` | Stream URLs |
| `AppSettings` / `SettingsStore` | all knobs as JSON in `com.cadence.app.prefs` | Any network resource |
| `StreamUrlCache` | `<id>` → `(url, expires_at)` in an in-memory LRU with TTL | Disk / DB writes — memory-only, never persisted |

Rationale: persisting playable URLs would leak authenticated YouTube resources into files
that could be scraped or leaked via backups. The in-memory-only cache ensures URLs are
ephemeral and automatically GC'd; every play re-resolves through the
`ResilientStreamResolver`.

## Testing Strategy

| Tier | Location | Framework | What Is Tested |
|---|---|---|---|
| Policy (reference implementation) | `policy/tests/test_resolver.py` | pytest (stdlib) | Exact behaviour of the resilience algorithm (9 passed) |
| ML model | `ml/tests/test_ranker.py` | pytest | Shape checks, export round-trip, embedding consistency (6 passed) |
| Android unit tests | `android/app/src/test/` | JUnit | 48 unit tests: resolver, cache, queue, settings, repositories — all passing |
| Device verification | `adb` + `uiautomator` / `dumpsys media_session` | manual, scripted | End-to-end playback, queue, playlists, downloads, lyrics, sleep timer, theme switching on a real device (2026-12-07, device 4009e4, LineageOS, no GMS) |

## Build Prerequisites (Android)

The Android module compiles only with:
- **JDK 17** (per AGP 8.x requirements)
- **Android SDK 35** (compileSdk / targetSdk), build-tools 34/35
- `JAVA_HOME` and `ANDROID_HOME` set for the invocation

The build loop below is **verified on this machine** (JDK 17 at `/usr/lib/jvm/java-17-openjdk`, SDK at `/opt/android-sdk`, Gradle 8.11.1 wrapper):

```bash
cd android
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew :app:assembleDebug :app:testDebugUnitTest --no-daemon
```

The generated debug APK lands at:

```
android/app/build/outputs/apk/debug/app-debug.apk
```

Install on a connected phone with `adb install -r app/build/outputs/apk/debug/app-debug.apk`;
`adb` lives in `/opt/android-sdk/platform-tools`.

## Known Limitations

Honest, current list — these are device-observed, not hypothetical:

- **Downloads are large and slow** — full-file downloads are 100+ MB per track and take a
  long time on slow networks; there is no smaller offline tier.
- **Settings "Add song" operates on queued tracks** — the add-to-playlist flow in the
  Settings screen acts on the current queue, not arbitrary search results.
- **Volume normalization is best-effort** — ReplayGain-lite often finds no loudness
  metadata in the stream, so normalization is inconsistent between tracks.
- **The ranker model is trained on synthetic sessions** — its track vocabulary is capped at
  64 IDs; recommendations are plausible but not personalized to real listening history.
- **No account sign-in** — search/streaming are anonymous (WebView PoToken only), so
  YouTube-side playlists/history are unavailable; the in-app Playlists tab is local.

## License & Source

cadence is released under GPL-3.0 (see `LICENSE`). Corresponding source is available at the project repository alongside each binary release, per GPLv3 Section 6.
