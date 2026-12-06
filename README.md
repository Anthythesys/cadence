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
| `android/` — Gradle project + Kotlin core + JVM tests | ✅ builds: `:app:assembleDebug` → `app-debug.apk`, `13` JVM tests pass |
| `android/.../YouTubeMusicBackend.kt` | ⚠️ stub: wire your real InnerTube/`innertubex` client here |
| UI | minimal Compose screen (queue + Recommend + settings) |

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
        └── kotlin/com/cadence/app/
            ├── playback/     ResilientStreamResolver (the fix), StreamUrlCache,
            │                 QueueRepository, CadencePlayerService
            ├── source/       LocalMusicSource (MediaStore), YouTubeMusicBackend (stub)
            ├── recommend/    RankerRunner (ONNX Runtime Mobile), ListeningHistory
            ├── config/       Settings
            └── ui/           MainActivity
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
# 13 JVM tests (resolver, cache, queue) — all passing
```

To install on a connected phone: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
(`adb` lives in `/opt/android-sdk/platform-tools`; add it via `sudo sdkmanager "platform-tools"`).

The app has a four-tab Material 3 UI (Home / Queue / Search / Settings): on-device
recommendations work, anonymous YouTube Music search works against the live InnerTube API,
settings persist across restarts, and local music can be scanned into the queue.
`YouTubeMusicBackend` uses `MetrolistGroup/innertubex` v0.5.2 (JitPack, GPL-3.0) for
stream extraction; `CadencePlayerService` is a real Media3 `MediaLibraryService`, so
play/pause/next are connected to a controller and the lock-screen metadata shows real titles.

Playback is fully working on LineageOS without Google Play Services: the app uses an
anonymous InnerTube client plus a WebView PoToken (BotGuard) provider, a remote player-config
repository with an embedded fallback, and passes the extracted stream headers through to
ExoPlayer. **Verified on a Redmi Note 8:** search → Play → `PlaybackState {state=PLAYING(3)}`.

Note: the app has **no sign-in** — search/streaming are anonymous, so it cannot access your
YouTube playlists or history yet.

## Persistence rule

**Never write a resolved stream URL to disk.** Room/JSON state holds metadata, queue order,
playback position and listening history only. Stream URLs are cached in memory with a TTL and
are always re-resolved at playback time. This is deliberate, based on the Meld investigation.

## Next steps before daily driving it

1. Add account sign-in (WebView) if you want your YouTube Music playlists and history.
2. Move the model from synthetic sessions to your real listening history and widen the
   track vocabulary beyond the current 64 IDs (requires retraining and a new ONNX artifact).
3. Consider porting spotatui's DJ knobs (vibe shift, fresh-only, recap, listening party)
   into the `Settings` panel; their hooks are already present in `config/Settings.kt`.

## Licensing

GPL-3.0. See [`NOTICE.md`](NOTICE.md) for attribution to Meld/Metrolist, spotatui and the
`ai-dev/tiny_trm` architecture research, plus a distribution checklist.
