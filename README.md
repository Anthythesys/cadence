# Cadence (working codename)

A new Android music app inspired by [Meld](https://github.com/FrancescoGrazioso/Meld)
(Kotlin/Media3 YouTube Music client) and [spotatui](https://github.com/LargeModGames/spotatui)
(customizable player with an AI "DJ").

It is **not** a patched copy of Meld. It is a fresh, GPL-3.0 codebase built around three ideas:

1. **Fix the playback stall** — Meld sees a song title but never starts audio because its
   stream-resolution error path neither refreshes credentials nor retries. See
   [`docs/BUG_ANALYSIS.md`](docs/BUG_ANALYSIS.md).
2. **Smarter song selection** — a tiny on-device next-track model adapted from the
   current `ai-dev/tiny_trm/loop_min.py` design (one shared looped block, frozen ternary
   substrate + rank-4 LoRA adapters, memory-only recurrence, qk/stream norms).
3. **More customization** — settings for weights, retry/cache behaviour, auto-queue,
   audio quality, local-first playback, and lock-screen controls.

## Current status

| Part | State |
|---|---|
| `ml/` — model, training, export, numpy inference | ✅ implemented, `6 passed` |
| `ml/artifacts/ranker.onnx` | ✅ exported, copied to Android assets |
| `policy/` — runnable reference of the retry fix | ✅ implemented, `9 passed` |
| `android/` — Gradle project + Kotlin app + JVM tests | ✅ builds: `:app:assembleDebug` → `app-debug.apk`, `48` unit tests pass |
| Stream backend | ✅ real anonymous InnerTube client via `innertubex` v0.5.2 (JitPack, GPL-3.0) + bundled WebView PoToken (BotGuard) minter — no GMS |
| UI | ✅ six-tab Material 3 app (Home / Queue / Search / Playlists / Downloads / History) + full PlayerScreen + Settings from the top-bar gear — device-verified (see below) |

## Layout

```
cadence/
├── README.md
├── NOTICE.md                 attribution + GPL compliance checklist
├── LICENSE                   GPL-3.0
├── docs/
│   ├── ARCHITECTURE.md       components, data flow, customization, build notes
│   └── BUG_ANALYSIS.md       Meld root cause + the fix algorithm
├── policy/                   Python reference implementation of the resolver policy + tests
├── ml/                       PyTorch model, synthetic sessions, training, ONNX/numpy export
│   └── artifacts/            ranker.npz, manifest.json, ranker.json, ranker.onnx
└── android/                  Gradle project
    └── app/src/main/
        ├── assets/           ranker.onnx, manifest.json
        └── kotlin/com/cadence/app/     (35 Kotlin files)
            ├── CadenceApp.kt   application object / DI root
            ├── config/         AppSettings (data class) + SettingsStore (SharedPreferences)
            ├── data/           Playlist + PlaylistRepository (JSON, clipboard export/import),
            │                   DownloadRepository (OkHttp streaming, .part rename, JSON index),
            │                   LyricsRepository (LRCLIB)
            ├── playback/       CadencePlayerService (media3 session), PlaybackController,
            │                   ResilientStreamResolver (the fix), StreamBackend,
            │                   StreamUrlCache (memory-only), QueueRepository
            ├── potoken/        bundled WebView PoToken (BotGuard) minter
            ├── recommend/      RankerRunner (ONNX Runtime Mobile), ListeningHistory
            ├── source/         YouTubeMusicBackend (innertubex), YouTubeSearch,
            │                   LocalMusicSource (MediaStore), AndroidPlayerConfigRepository
            ├── ui/             MainActivity + Home/Queue/Search/Playlists/Downloads/
            │                   History/Library/Player/Settings screens, Theme
            └── util/           Result helpers
```

## Quick start

### 1. Train / re-export the model

System Python is PEP-668-managed, so use a venv with the system site packages:

```bash
python3 -m venv --system-site-packages ~/.cache/cadence-venv
~/.cache/cadence-venv/bin/pip install onnx onnxscript
cd ml
PYTHONPATH=. ~/.cache/cadence-venv/bin/python train.py --epochs 20
```

Artifacts land in `ml/artifacts/`. Copy `ranker.onnx` and `manifest.json` into
`android/app/src/main/assets/` if you retrain.

Without `onnx` installed, training still writes `ranker.npz`, `manifest.json` and
`ranker.json`, and records why ONNX was skipped in `artifacts/ONNX_STATUS.md`.

### 2. Run the tests available here

```bash
cd ml     && PYTHONPATH=. pytest -q tests      # 6 passed
cd policy && pytest -q tests                   # 9 passed
```

### 3. Build the Android app (verified on this machine)

JDK 17, Android SDK 35, build-tools 34/35 and a Gradle 8.11.1 wrapper are already set up:

```bash
cd android
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew :app:assembleDebug :app:testDebugUnitTest --no-daemon
# APK: android/app/build/outputs/apk/debug/app-debug.apk
# 48 unit tests — all passing
```

To install on a connected phone: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
(`adb` lives in `/opt/android-sdk/platform-tools`; add it via `sudo sdkmanager "platform-tools"`).

The app is a six-tab Material 3 app with a full-screen player:

- **Home** — on-device recommendations from the ONNX ranker, plus quick access to the queue.
- **Queue** — queued tracks, a local-music scan, and per-track "add to playlist".
- **Search** — as-you-type, debounced anonymous YouTube Music search (InnerTube via `innertubex`).
- **Playlists** — user playlists (JSON persistence, export/import via the clipboard).
- **Downloads** — full-file offline downloads with live progress (see known limitations).
- **History** — listening history (track, title, artist, when).
- **PlayerScreen** — expand from the mini-player to the full player (portrait and landscape);
  sleep timer with live countdown, a lyrics toggle backed by LRCLIB, and album art loaded
  with Coil from `MediaMetadata.artworkUri`.
- **Settings** — opened from the top-bar gear (previously an unreachable dead screen). Model
  knobs (temperature / novelty / freshness / diversity weights), playback & queue settings,
  stream-cache TTL, queue lookahead, sleep-timer minutes, theme (System/Light/Dark, switches
  live), audio quality, and gapless / normalize / lyrics / wifi-only switches.

All of the above was **device-verified on 2026-12-07 (device 4009e4)** on LineageOS without
Google Play Services: anonymous InnerTube search, the bundled WebView PoToken (BotGuard)
minter, a remote player-config repository with an embedded fallback, and the extracted stream
headers passed through to ExoPlayer. Playback was confirmed via `uiautomator` / `dumpsys` —
e.g. search → Play → `PlaybackState {state=PLAYING(3)}` — with the queue, playlists,
downloads, lyrics, sleep timer, live theme switching and the full player all exercised on-device.
`CadencePlayerService` is a real media3 `MediaLibraryService`, so play/pause/next are
connected to a controller, the lock-screen metadata shows real titles, and the
`ResilientStreamResolver` resolves `app://<id>` media items with credential refresh + retry,
records listening history on auto-transition/`ENDED`, and applies ReplayGain-lite loudness
normalization plus gapless playback.

Note: the app has **no sign-in** — search/streaming are anonymous, so it cannot access your
YouTube playlists; the in-app Playlists tab is a local, offline feature.

### Verifying on-device (recipes used for the device verification)

```bash
# app + playback state
adb shell dumpsys media_session | grep -iE 'package|state|title'
adb shell dumpsys activity activities | grep -i cadence   # which screen is showing

# UI hierarchy of the current screen
adb shell uiautomator dump && adb pull /sdcard/window_dump.xml

# install + run the JVM test suite on the device's build machine
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

## Persistence rule

**Never write a resolved stream URL to disk.** JSON/prefs state holds metadata, queue order,
playback position and listening history only. Stream URLs are cached in memory with a TTL and
are always re-resolved at playback time. This is deliberate, based on the Meld investigation.

## Known limitations

Being honest about what is rough today:

- **Downloads are big and slow** — full-file downloads are 100+ MB per track, which is slow
  on slow networks. There is no quality/size tier for offline files.
- **Settings "Add song" operates on queued tracks** — the add-to-playlist flow in the
  Settings screen acts on the current queue, not on arbitrary search results.
- **Loudness normalization is best-effort** — ReplayGain-lite normalization often has no
  loudness metadata to work from, so volume balancing is inconsistent between tracks.
- **The ranker model is trained on synthetic sessions** — recommendations are plausible but
  not personalized; the track vocabulary is capped at 64 IDs.

## Next steps before daily driving it

1. Add account sign-in (WebView) if you want your YouTube Music playlists and history.
2. Move the model from synthetic sessions to your real listening history and widen the
   track vocabulary beyond the current 64 IDs (requires retraining and a new ONNX artifact).
3. Consider porting spotatui's DJ knobs (vibe shift, fresh-only, recap, listening party)
   into the `Settings` panel; their hooks are already present in `config/Settings.kt`.

## Licensing

GPL-3.0. See [`NOTICE.md`](NOTICE.md) for attribution to Meld/Metrolist, spotatui and the
`ai-dev/tiny_trm` architecture research, plus a distribution checklist.
