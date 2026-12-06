# ARCHITECTURE — cadence

## Overview

cadence is a clean-room Android client for YouTube Music that combines resilient stream resolution with an on-device transformer-based next-track ranking engine. It is **not** a fork of any existing application; it re-implements its architecture from first principles while drawing inspiration from upstream designs documented in the Attribution section below.

## Goals

1. **Resilient playback** — resolve and play YouTube Music tracks despite YouTube's bot-detection (PoToken, visitor-data, client token rotation) by detecting `StreamResolveException` early and refreshing credentials before giving up or auto-skipping.
2. **AI-driven queue continuation** — rank candidate next-tracks from listening history using a tiny transformer model (~15–51 k params), consuming an ONNX artifact at runtime.
3. **Local-file support** — fall back to device-local audio when the source flag requests it.
4. **Full user control** — streaming bitrate, DJ-backend choices, theme overrides via YAML config (inspired by spotatui).
5. **GPL-3.0 compliance** — the entire app is distributed as free software under GPL-3.0.

## Stack

| Layer | Technology |
|---|---|
| UI | Kotlin, Jetpack Compose (Material 3) |
| Media Engine | AndroidX Media3 ExoPlayer (`ExoPlayer` + `DefaultHttpDataSource`) |
| Stream Resolution | Custom backend wrapping `innertubex::InnerTubeExtractor.extract()` |
| Persistence | Room DB (`FormatEntity`, `PersistPlayerState`, `QueueRepository`) — **never stores playable URLs** |
| Ranking Model | Python-trained transformer → exported to ONNX (`artifacts/ranker.onnx`) → consumed via ONNX Runtime Mobile on Android |
| Configuration | `~/.config/cadence/config.yml` (YAML), mirroring spotatui-style ergonomics |
| CI / Build | Gradle; requires JDK 17 + Android SDK 35 (note: unavailable on this build machine) |

## Component Diagram (textual)

```
┌─────────────────────────────────────────────────────────────┐
│  CadenceActivity  (Compose UI)                              │
│  ┌───────────┐  ┌──────────────────────────────────────┐   │
│  │ NowPlaying│  │ SettingsPanel (YAML-driven knobs)    │   │
│  └─────┬─────┘  └──────────────────────────────────────┘   │
│        │                                                    │
│        ▼                                                    │
│  ┌──────────────────────────────────────────────────────┐   │
│  │ CadencePlayerService (Media3 ExoPlayer wrapper)       │   │
│  │  ┌──────────────┐  ┌──────────────────────────────┐  │   │
│  │  │ Resilient     │  │ RankerRunner                 │  │   │
│  │  │ StreamResolver│  │  · load artifacts/ranker.onnx│  │   │
│  │  └──────┬───────┘  └──────────────┬───────────────┘  │   │
│  │         │                         │                   │   │
│  │         │                         │                   │   │
│  │  ┌──────▼───────┐  ┌──────────────▼───────────────┐  │   │
│  │  │ StreamBackend │  │ ListeningHistory             │  │   │
│  │  │  · YouTubeMusic│  │  · recent tracks             │  │   │
│  │  │  · LocalFiles  │  │  · embeddings                │  │   │
│  │  └──────────────┘  └──────────────────────────────┘  │   │
│  │                                                      │   │
│  │  ┌──────────────────┐  ┌─────────────────────────┐  │   │
│  │  │ StreamUrlCache   │  │ QueueRepository          │  │   │
│  │  │ (in-memory 500-TTL)│ │ (Room: FormatEntity,    │  │   │
│  │  │                  │  │  PersistPlayerState,      │  │   │
│  │  │  ⚠ NO URL stored │  │  QueueItem)               │  │   │
│  │  └──────────────────┘  └─────────────────────────┘  │   │
│  └──────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────┘
```

## Data Flow — Playing a Song

```
User taps track (video_id "dQw4w9WgXcQ")
  │
  ▼
CadencePlayerService.play(video_id)
  │
  ├─► StreamUrlCache.get(video_id) ──hit──► use cached URL
  │                                          │
  │                                         miss
  │                                          │
  ▼                                          ▼
ResilientStreamResolver.resolve(video_id)
  │
  ├─► inner Backend.fetch(video_id)
  │       │
  │       ├─ success ──► cache URL (TTL 600 s); return to caller
  │       │
  │       └─ StreamResolveException
  │              │
  │              ├─► ClientFailureStore.clear()
  │              ├─► CredentialRefresher.refresh()
  │              ├─► fetch(video_id, new_nonce)   ← retry once
  │              │       │
  │              │       ├─ success ──► same path
  │              │       └─ failure ──► cache negative (TTL 300 s)
  │              │
  │              └─► return Failure(reason)
  │                     │
  │                     ├─► MusicService maps to PlaybackException
  │                     └─► only then skipOnError() (if configured)
  │
  ▼
ExoPlayer.setDataSource(fresh Url)
  │
  ▼
MediaPlayerControl → UI updates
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

## Customization Knobs (from `~/.config/cadence/config.yml`)

Inspired by spotatui's configuration UX; defaults shown in brackets.

| Key | Type | Default | Description |
|---|---|---|---|
| `streaming_bitrate` | string | `"medium"` | Audio quality tier (`low`, `medium`, `high`) |
| `source` | string | `"youtube_music"` | `"youtube_music"` \| `"local_files"` \| `"mixed"` |
| `cache_ttl_seconds` | int | `600` | Positive-cache TTL for resolved stream URLs |
| `negative_cache_ttl_seconds` | int | `300` | Negative-cache TTL after a failed resolution |
| `retry_count` | int | `1` | Number of credential-refresh retries per resolve attempt |
| `dj_backend` | string | `"none"` | `"none"` \| `"spotatui_compatible"` |
| `dj_batch_size` | int | `10` | Number of candidates scored per DJ inference pass |
| `dj_history_period` | int | `3600` | Time window (seconds) for listening-history recall |
| `playback_poll_seconds` | float | `0.5` | Interval between player-state polling ticks |
| `theme` | object | `{fg: "#FFFFFF", bg: "#121212", accent: "#BB86FC"}` | Material 3 colour tokens |
| `ranker_enabled` | bool | `true` | Toggle the on-device ranking pipeline |

All knobs can be changed at runtime without restarting the service.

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

The following rules are enforced by the data-access layer:

| Entity | Stored Fields | Never Stores |
|---|---|---|
| `FormatEntity` | itag, mime, bitrate, sample_rate, codec, `playbackUrl` (format metadata, NOT the downloadable media URL) | Playable media URL |
| `PersistPlayerState` | current position ms, current index, shuffle flag | Any network resource |
| `QueueRepository` | track IDs, titles, durations, artists | Stream URLs |
| `StreamUrlCache` | video_id → `(url, expires_at)` in an in-memory LRU dict | Disk / DB writes |

Rationale: persisting playable URLs would leak authenticated YouTube resources into the Room database, where they could be scraped or leaked via backups. The in-memory-only cache ensures URLs are ephemeral and automatically GC'd.

## Testing Strategy

| Tier | Location | Framework | What Is Tested |
|---|---|---|---|
| Policy (reference implementation) | `policy/tests/test_resolver.py` | pytest (stdlib) | Exact behaviour of the resilience algorithm |
| ML model | `ml/tests/test_ranker.py` | pytest | Shape checks, export round-trip, embedding consistency |
| Android instrumentation | `android/app/src/androidTest/` *(not created in this dispatch)* | androidx.test | End-to-end playback flow on emulator/device |
| Unit tests (future) | `android/app/src/test/` | JUnit 5 / MockK | Resolver class on host JVM with fakes |

Note: Android unit/instrumentation tests require the full Android SDK toolchain. They cannot be run on this machine because the JDK 17 / Android SDK 35 toolchain is not installed. See "Build Prerequisites" below.

## Build Prerequisites (Android)

The Android module compiles only with:
- **JDK 17** (or later, per AGP 8.x requirements)
- **Android SDK 35** (compileSdk / targetSdk)
- `ANDROID_HOME` and `JAVA_HOME` correctly set

This machine does **not** have either of these available, so building the APK must be done on a development workstation or CI runner that provides them. The command from the project root is:

```bash
./gradlew :app:assembleFossDebug
```

The generated debug APK lands at:

```
android/app/build/outputs/apk/universalFoss/debug/app-universal-foss-debug.apk
```

## License & Source

cadence is released under GPL-3.0 (see `LICENSE`). Corresponding source is available at the project repository alongside each binary release, per GPLv3 Section 6.
