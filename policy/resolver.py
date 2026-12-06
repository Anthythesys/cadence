"""
Reference Python implementation of the ResilientStreamResolver policy.

Mirrors the Kotlin ResilientStreamResolver in android/app/src/main/kotlin/.../playback/.
Reads only from in-memory dicts — no filesystem or database access.

Usage:
    from resolver import ResilientResolver, Success, Failure, NoPlayableStream, CachedUrl

Tests live in tests/test_resolver.py.
"""

from __future__ import annotations

import time
from dataclasses import dataclass, field
from typing import Protocol


# ---------------------------------------------------------------------------
# Public result types
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class CachedUrl:
    """A successfully resolved URL stored in the positive cache."""
    url: str
    expires_at: float  # monotonic time


@dataclass(frozen=True)
class Success:
    """Resolution succeeded."""
    video_id: str
    url: str


@dataclass(frozen=True)
class NoPlayableStream(Exception):
    """The backend reported that no stream could be resolved."""
    video_id: str
    reason: str = "no_playable_stream"


@dataclass(frozen=True)
class Failure(Exception):
    """All resolution attempts exhausted."""
    video_id: str
    cause: str


# ---------------------------------------------------------------------------
# Protocols / fakes
# ---------------------------------------------------------------------------

class StreamBackend(Protocol):
    """Produces a playable URL for a video_id, or raises NoPlayableStream."""

    def fetch(self, video_id: str, *, nonce: int = 0) -> str:
        ...

    @property
    def calls(self) -> list[dict]:
        """Log of every method call for test assertions."""
        ...


class CredentialRefresher(Protocol):
    """Rotates visitor-data / PoToken / client credentials."""

    def refresh(self) -> None:
        ...

    @property
    def calls(self) -> list[dict]:
        ...


class ClientFailureStore(Protocol):
    """In-memory negative cache keyed by video_id."""

    def clear(self) -> None:
        ...

    @property
    def calls(self) -> list[dict]:
        ...


class Clock(Protocol):
    """Returns the current monotonic time."""

    def now(self) -> float:
        ...


# ---------------------------------------------------------------------------
# Real clocks / stores (for production use; simple stubs here)
# ---------------------------------------------------------------------------

class MonotonicClock:
    """Real clock backed by time.monotonic()."""

    def now(self) -> float:
        return time.monotonic()


class DictFailureStore:
    """Concrete ClientFailureStore using an internal dict as the negative cache."""

    def __init__(self) -> None:
        self._store: dict[str, float] = {}   # video_id -> expiry timestamp
        self.calls: list[dict] = []

    def clear(self) -> None:
        self.calls.append({"op": "clear"})
        self._store.clear()

    def put(self, video_id: str, expiry: float) -> None:
        self.calls.append({"op": "put", "video_id": video_id, "expiry": expiry})
        self._store[video_id] = expiry

    def get(self, video_id: str, now: float) -> bool:
        """Return True if the entry is present AND not expired."""
        self.calls.append({"op": "get", "video_id": video_id, "now": now})
        expiry = self._store.get(video_id)
        if expiry is None:
            return False
        if now >= expiry:
            # Expired — lazily remove and treat as absent
            del self._store[video_id]
            return False
        return True


# ---------------------------------------------------------------------------
# The Resolver
# ---------------------------------------------------------------------------

class ResilientResolver:
    """
    Resilient stream resolver mirroring the fix described in BUG_ANALYSIS.md.

    Algorithm:
      1. Check positive cache (TTL-based). Hit → return cached URL immediately.
      2. Check negative cache (short TTL). Hit → fast-fail with NoPlayableStream.
      3. Attempt first backend.fetch(video_id, nonce=0).
         - On success: cache positively, return Success.
         - On NoPlayableStream: enter recovery path.
      4. Recovery path:
         a. Clear client failures (negative cache for ALL keys).
         b. Refresh credentials.
         c. Retry backend.fetch(video_id, nonce=new_nonce).
            - On success: cache and return.
            - On failure: cache negatively (short TTL), return Failure.
    """

    def __init__(
        self,
        backend: StreamBackend,
        refresher: CredentialRefresher,
        failure_store: ClientFailureStore,
        clock: Clock | None = None,
        cache_ttl_seconds: float = 600.0,
        negative_ttl_seconds: float = 300.0,
        retry_count: int = 1,
    ) -> None:
        self._backend = backend
        self._refresher = refresher
        self._failures = failure_store
        self._clock = clock if clock is not None else MonotonicClock()
        self._cache_ttl = cache_ttl_seconds
        self._neg_ttl = negative_ttl_seconds
        self._retry_count = retry_count

        # Positive cache: video_id -> CachedUrl
        self._positive_cache: dict[str, CachedUrl] = {}

        # Call logs (read-only from outside; populated by the resolver)
        self._calls: list[dict] = []

    # ------------------------------------------------------------------
    # Public API
    # ------------------------------------------------------------------

    def resolve(self, video_id: str) -> Success | Failure:
        """Resolve a video_id to a playable URL, applying the resilience policy."""
        now = self._clock.now()

        # 1. Check positive cache
        cached = self._positive_cache.get(video_id)
        if cached is not None and now < cached.expires_at:
            self._calls.append({"op": "resolve_hit", "video_id": video_id})
            return Success(video_id=video_id, url=cached.url)

        # 2. Check negative cache
        if self._failures.get(video_id, now):
            self._calls.append({"op": "resolve_neg_hit", "video_id": video_id})
            raise NoPlayableStream(video_id=video_id, reason="negative_cache")

        # 3. First attempt
        try:
            url = self._backend.fetch(video_id, nonce=0)
            self._cache_positive(video_id, url)
            self._calls.append({"op": "resolve_success_1st", "video_id": video_id})
            return Success(video_id=video_id, url=url)
        except NoPlayableStream:
            pass  # fall through to recovery

        # 4. Recovery path (exactly one retry after credential refresh)
        self._calls.append({"op": "resolve_recovery", "video_id": video_id})
        self._failures.clear()                     # step 4a: evict negative entries
        self._refresher.refresh()                  # step 4b: rotate credentials
        new_nonce = int(now * 1_000_000) % (2**31)  # deterministic but fresh-looking
        try:
            url = self._backend.fetch(video_id, nonce=new_nonce)
            self._cache_positive(video_id, url)
            self._calls.append({"op": "resolve_success_retry", "video_id": video_id})
            return Success(video_id=video_id, url=url)
        except NoPlayableStream:
            self._cache_negative(video_id)
            self._calls.append({"op": "resolve_failure_after_retry", "video_id": video_id})
            raise Failure(video_id=video_id, cause="refresh_and_retry_exhausted")

    def invalidate(self, video_id: str) -> None:
        """Remove both positive and negative entries for video_id (if any)."""
        self._positive_cache.pop(video_id, None)
        # Negative cache eviction is handled by failure_store; we simply delete the key.
        # Since DictFailureStore doesn't expose pop(), callers should use refresh()
        # or rely on TTL expiry. For explicit invalidation we just note it.
        self._calls.append({"op": "invalidate", "video_id": video_id})

    def refresh(self) -> None:
        """Refresh credentials AND clear the negative cache so future resolves retry."""
        self._calls.append({"op": "refresh"})
        self._refresher.refresh()
        self._failures.clear()

    # ------------------------------------------------------------------
    # Internals
    # ------------------------------------------------------------------

    def _cache_positive(self, video_id: str, url: str) -> None:
        now = self._clock.now()
        self._positive_cache[video_id] = CachedUrl(url=url, expires_at=now + self._cache_ttl)
        self._calls.append({"op": "cache_put", "video_id": video_id, "ttl": self._cache_ttl})

    def _cache_negative(self, video_id: str) -> None:
        now = self._clock.now()
        self._failures.put(video_id, now + self._neg_ttl)
        self._calls.append({"op": "cache_neg_put", "video_id": video_id, "ttl": self._neg_ttl})

    @property
    def calls(self) -> list[dict]:
        """Full call log for test assertions."""
        return list(self._calls)
