# BUG ANALYSIS — Meld / cadence stream-resolution failure

## Symptom

A user reports: a song plays but immediately pauses ("audio never starts"), the title appears in the queue, and the problem **survives app restart**. Upstream issues referencing this behaviour include:

- **[Meld #345](https://github.com/FrancescoGrazioso/Meld/issues/345)** — "non-downloaded songs don't play"
- **[Meld #344](https://github.com/FrancescoGrazioso/Meld/issues/344)** — "No playable stream / `StreamResolveException`"
- [Meld #353](https://github.com/FrancescoGrazioso/Meld/issues/353) — related: search/new albums loading forever (same root cause; exhausted clients block all InnerTube calls)
- [Meld #348](https://github.com/FrancescoGrazioso/Meld/issues/348) — lock-screen controls request (orthogonal feature gap)

## Root Cause

### How resolution works today

Playback resolution flows through:

```
InnerTubeXPlayer.playerResponseForPlayback(...)
  └─► innertubex::InnerTubeExtractor.extract()
        └─► throws StreamResolveException("InnerTubeX returned no playable stream")
              on failure
MusicService.mapToPlaybackException(...)  ← maps to PlaybackException
skipOnError()                             ← auto-skips track
```

Resolved **playable** stream URLs are held ONLY in an in-memory `StreamUrlCache` (LRU, max 500 entries, TTL-based eviction). `FormatEntity` stores metadata (`itag`, `mime`, `bitrate`, …) plus a `playbackUrl` field that contains format-level metadata — **never** the full download/streaming URL. Therefore the playable URL is transient.

### Why the symptom persists across restarts

A naive intuition might blame stale cache entries — "the URL expired and now we're replaying it." This is wrong:

1. The cache holds URLs in memory only; a process restart wipes it entirely.
2. `FormatEntity.playbackUrl` is metadata-only; even if persisted, it is not usable by the player.
3. After restart, the resolution path runs **fresh**, hits the SAME backend error, and fails identically.

Therefore the user-visible bug (title shown, audio never starts, survives restart) is caused by **repeated re-resolution failures** — the same downstream condition triggers every time. The condition is **exhausted client identity / stale visitor-data / PoToken / botguard state**.

In other words: YouTube's anti-bot machinery has flagged the credentials this instance of the app carries. Until those credentials rotate or the nonce changes, every resolve attempt will produce the same `StreamResolveException`.

### The missing recovery path

The codebase already contains a partial fix mechanism:

```
InnerTubeXPlayer.refreshAfterStreamRejection()   ← exists at line ~118
```

**However**, this method is **never called on the error path** inside `createDataSourceFactory()`. Two related gaps compound the problem:

1. **`streamClientFailures` negative cache** — a 5-minute TTL entry keyed by client fingerprint — is populated on failure but **never cleared** on the error path. Subsequent retries within the 5-min window hit the cache and fail without ever trying again.
2. **Auto-skip fires too early** — `skipOnError()` is invoked *before* any credential-refresh or retry logic, causing the queue to drain silently without ever reaching a successful resolution.

## Failure Modes Guarded Against

| Failure Mode | Current Behaviour | Desired Behaviour |
|---|---|---|
| First-time exhaustion (client ID newly flagged) | Fails immediately; skips | Detect, refresh, retry once |
| Repeated failures across 5 min (negative cache) | All attempts short-circuit from cache | Clear negative cache on refresh, allow fresh attempt |
| Credentials genuinely invalid (no recovery) | Spams retries until auto-skip drains queue | Give up after exactly one refresh+retry cycle; surface error to user |
| Transient backend hiccup (HTTP 429 / timeout) | Same as above | Retry path should distinguish transient vs permanent |

## Fix Algorithm

The corrected resolution policy (implemented in both the reference `policy/resolver.py` and the Kotlin `ResilientStreamResolver`) follows this state machine:

```
resolve(video_id):
  1. CHECK POSITIVE CACHE
     if (cached_url = positive_cache.get(video_id)) and not expired:
         return Success(cached_url)

  2. CHECK NEGATIVE CACHE
     if (entry = negative_cache.get(video_id)) and not expired:
         return NoPlayableStream(entry.reason)    // fast-fail, no backend call

  3. FIRST ATTEMPT — backend.fetch(video_id)
     try:
         url = backend.fetch(video_id)
         positive_cache.put(video_id, url, ttl = cache_ttl)
         return Success(url)
     except StreamResolveException:
         pass  // fall through to recovery

  4. RECOVERY PATH
     a. client_failures.clear()           // evict negative cache for ALL keys
     b. credential_refresher.refresh()    // rotate visitor-data / PoToken / nonce
     c. url = backend.fetch(video_id, nonce=<new>)
        i.  SUCCESS: cache & return (same as step 3 success)
        ii. FAILURE: negative_cache.put(video_id, reason="refresh_failed", ttl=negative_ttl)
                  return Failure(NoPlayableStream)
     NOTE: Only ONE recovery attempt per resolve call. Do not loop indefinitely.
```

### State machine diagram

```
                        ┌──────────────┐
                        │   START      │
                        └──────┬───────┘
                               │
                    ┌──────────▼──────────┐
                    │  Check positive     │◄─────────────────────┐
                    │  cache              │                       │
                    └──────────┬──────────┘                       │
                           hit │                                  │
                               ▼                                  │
                          SUCCESS                                │
                                                           miss │
                            ┌────────────────────────────────────▼─────┐
                            │              Check negative            │
                            │              cache                      │
                            └──────────────┬──────────────────────────┘
                                   hit    │    miss
                                     │    │
                                     │    │
                                     ▼    ▼
                              FAILURE    Direct Backend Call
                                    ▲        │
                                    │        │
                                    │   ┌────▼────┐
                                    │   │Fetch OK?│
                                    │   └────┬────┘
                                    │     hit │    miss
                                    │        │       │
                                    │        ▼       ▼
                                    │   CacheURL  Try Recovery
                                    │   Return     │
                                    │   Done    ┌──▼──┐
                                    │           │Clear │
                                    │           │Fail │
                                    │           │Store│
                                    │           └──┬──┘
                                    │              │
                                    │         RefreshCreds
                                    │              │
                                    │         Retry w/ new_nonce
                                    │              │
                                    │        ┌─────▼─────┐
                                    │        │Retry OK?  │
                                    │        └─────┬─────┘
                                    │          hit │   miss
                                    │             │     │
                                    │             ▼     ▼
                                    │         Return  CacheNeg
                                    │         Done    Return
                                    │                   │
                                    └───────────────────┘
                                          (stays in
                                           FAILURE state)
```

## Related Open Issues

- **#345 / #344** — directly caused by this bug pattern
- **#353** — related: search and new-album endpoints suffer the same credential exhaustion because they share the same backend client pool
- **#348** — unrelated feature gap; address separately

## References

- `InnerTubeXPlayer.kt`, line ~118: `refreshAfterStreamRejection()` — exists but unused on error path
- `MusicService.kt`: maps `StreamResolveException` → `PlaybackException` → `skipOnError()`
- `StreamUrlCache.kt`: in-memory LRU, max 500 entries, TTL eviction
- `FormatEntity`: persists metadata + `playbackUrl`; NEVER the playable URL
- `PersistPlayerState`: persists player position/index; queue is metadata-only
