# Cadence Agent Control API (v0.4.0)

Cadence exposes a local HTTP JSON endpoint so an agent can drive and inspect the app while working as an assistant. It listens on **loopback only** (`127.0.0.1:8765`) and needs no new dependencies.

## Setup

The endpoint is **off by default** and token-gated, so no other app on the device can drive Cadence unless you turn it on:

1. Open **Settings → Automation** and enable **Allow automation**. A token is generated automatically (shown there, with Copy and Regenerate).
2. Forward a host port and check the always-open `/ping`:

```bash
adb -s <serial> forward tcp:8765 tcp:8765

# Ping
curl -s http://127.0.0.1:8765/ping
# {"ok":true,"action":"ping","message":"ok","data":{},"items":[]}
```

3. Send commands as a JSON `POST` to `/command`, including the token in the `X-Cadence-Token` header.
   A missing or wrong token returns HTTP `401` with `{"ok":false,"action":"unauthorized",...}`:

```bash
curl -s -X POST http://127.0.0.1:8765/command \
  -H 'Content-Type: application/json' \
  -H "X-Cadence-Token: $TOKEN" \
  -d '{"action":"play_song","id":"dQw4w9WgXcQ","title":"Never Gonna Give You Up","artist":"Rick Astley"}'
```

Every response is `{ "ok": bool, "action": ..., "message": ..., "data": {...}, "items": [...] }`. Unknown actions / bad JSON return `ok:false` with a message.

## Commands

### Playback
| action | fields | effect |
|---|---|---|
| `play_song` | `id`, `title?`, `artist?`, `thumbnailUrl?` | starts the song (YouTube id or `spotify:` id) and makes it the only queue item |
| `next` / `previous` | — | transport next / previous |
| `restart` | — | seek to 0 |
| `seek` | `positionMs` OR `fraction` (0.0–1.0) | jump to a position |
| `pause` / `resume` | — | pause / resume |
| `state` | — | current title/artist/id/position/duration/playing + queue size/index |

### Library / playlists
| action | fields | effect |
|---|---|---|
| `list_playlists` | — | returns playlists (`items`: id, name, count) |
| `read_playlist` | `playlist` (id or exact name) | returns the playlist's songs (`items`) |
| `select_playlist` | `playlist` (id or name) | opens that playlist in the UI (Playlists tab must be visible) |
| `remove_song` | `id` | removes a song from the persisted queue |
| `like_song` | `id?`, `title?`, `artist?` | toggles the like state (uses the current track when `id` is absent) |
| `move_song` | `id`, `index` | reorders a queued song to an absolute position **without interrupting playback** |
| `hide_song` | `id` | hides a track from recommendations for 3 days (`value` may set days) |
| `list_hidden` | — | lists the ids currently hidden from recommendations |
| `preview_song` | `id`, `title?`, `artist?` | opens the player as a **read-only preview** — metadata only, playback unchanged |

### Discovery / speed dial / updates
| action | fields | effect |
|---|---|---|
| `play_recommended` | — | plays the currently rendered "Recommended for you" list |
| `play_speed_dial` | — | plays an auto-built speed-dial queue |
| `refresh_recommended` | — | bumps the refresh signal (regenerates recommendations) |
| `check_queue` | — | returns the persisted queue (`items`: index, id, title, artist, source, durationMs) |
| `search` | `query` | runs a YouTube Music search (`items`: id, title, artist, type) |
| `check_updates` | — | triggers a manual in-app update check |
| `help` | — | lists all supported actions |

## Notes
- Player/UI-affecting actions are marshalled to the main thread; the HTTP call blocks until done.
- `play_recommended`, `play_speed_dial`, `refresh_recommended` and `select_playlist` only work while the relevant screen (Home / Playlists) is composed; otherwise they reply with an error.
- The server starts in `CadenceApp.onCreate()`; the playback controller is registered by `MainActivity`. If you call before the player connects, transport actions return "player not connected".
- To test the app faster: chain `search` → `play_song` → `state` → `next` → `like_song` → `check_queue`.
