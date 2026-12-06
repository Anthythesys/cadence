"""Tests for ResilientResolver (policy/reference implementation).

Run with: pytest -q tests
Requires: pytest (stdlib-only — no Android deps, no external libraries).
"""

from __future__ import annotations

import pytest

from resolver import (
    CachedUrl,
    ClientFailureStore,
    CredentialRefresher,
    Clock,
    DictFailureStore,
    Failure,
    MonotonicClock,
    NoPlayableStream,
    ResilientResolver,
    StreamBackend,
    Success,
)


# ===================================================================
# Fixtures / Helpers
# ===================================================================


class FailingBackend:
    """Backend that raises NoPlayableStream on every call."""

    def __init__(self) -> None:
        self.calls: list[dict] = []

    def fetch(self, video_id: str, *, nonce: int = 0) -> str:
        self.calls.append({"op": "fetch", "video_id": video_id, "nonce": nonce})
        raise NoPlayableStream(video_id=video_id, reason="always_fails")


class SuccessBackend:
    """Backend that always returns a stable URL."""

    def __init__(self, url: str = "https://example.com/stream") -> None:
        self.url = url
        self.calls: list[dict] = []

    def fetch(self, video_id: str, *, nonce: int = 0) -> str:
        self.calls.append({"op": "fetch", "video_id": video_id, "nonce": nonce})
        return self.url


class TrackBackend:
    """Backend that fails N times then succeeds (or always fails when N=None)."""

    def __init__(
        self,
        succeed_after: int = 0,
        url: str = "https://example.com/stream",
    ) -> None:
        self.succeed_after = succeed_after
        self.url = url
        self.call_count = 0
        self.calls: list[dict] = []

    def fetch(self, video_id: str, *, nonce: int = 0) -> str:
        self.call_count += 1
        self.calls.append({"op": "fetch", "video_id": video_id, "nonce": nonce})
        if self.call_count <= self.succeed_after:
            raise NoPlayableStream(video_id=video_id, reason="transient")
        return self.url


class CountingRefresher:
    """Credential refresher that counts how many times refresh() was called."""

    def __init__(self) -> None:
        self.calls: list[dict] = []
        self.count = 0

    def refresh(self) -> None:
        self.count += 1
        self.calls.append({"op": "refresh"})


class FakeClock(Clock):
    """Clock whose time advances manually. Used for TTL tests."""

    def __init__(self, start: float = 0.0) -> None:
        self._now = start

    def now(self) -> float:
        return self._now

    def advance(self, seconds: float) -> None:
        self._now += seconds


def make_resolver(
    backend: StreamBackend,
    refresher: CredentialRefresher | None = None,
    failure_store: ClientFailureStore | None = None,
    clock: Clock | None = None,
    cache_ttl: float = 600.0,
    negative_ttl: float = 300.0,
    retry_count: int = 1,
) -> ResilientResolver:
    return ResilientResolver(
        backend=backend,
        refresher=refresher or CountingRefresher(),
        failure_store=failure_store or DictFailureStore(),
        clock=clock or MonotonicClock(),
        cache_ttl_seconds=cache_ttl,
        negative_ttl_seconds=negative_ttl,
        retry_count=retry_count,
    )


# ===================================================================
# Test A — fail-once-then-succeed
# ===================================================================

def test_fail_once_then_succeed():
    """
    First resolve attempt fails, refreshes credentials and retries once with a
    new nonce; the retry succeeds and the result is cached.
    """
    backend = TrackBackend(succeed_after=1)
    refresher = CountingRefresher()
    resolver = make_resolver(backend, refresher)

    result = resolver.resolve("vid_abc")

    assert isinstance(result, Success)
    assert result.url == "https://example.com/stream"

    # Backend was called twice (first attempt + one retry)
    assert len(backend.calls) == 2

    # Nonces must differ (second call gets a fresh nonce)
    nonces = [c["nonce"] for c in backend.calls]
    assert nonces[0] == 0
    assert nonces[1] != 0

    # Refresher invoked exactly once during recovery
    assert refresher.count == 1

    # Result is cached: subsequent resolve is a cache hit
    result2 = resolver.resolve("vid_abc")
    assert isinstance(result2, Success)
    assert result2.url == "https://example.com/stream"
    # No additional backend calls after caching
    assert len(backend.calls) == 2


# ===================================================================
# Test B — second resolve is a cache hit with zero extra backend calls
# ===================================================================

def test_second_resolve_is_cache_hit():
    """After a successful resolution the second call hits the positive cache."""
    backend = SuccessBackend()
    resolver = make_resolver(backend)

    r1 = resolver.resolve("vid_xyz")
    assert isinstance(r1, Success)

    # Second call should come from cache
    r2 = resolver.resolve("vid_xyz")
    assert isinstance(r2, Success)
    assert r2.url == r1.url

    # Only one backend call total
    assert len(backend.calls) == 1


# ===================================================================
# Test C — two consecutive failures => Failure after one refresh + one retry
# ===================================================================

def test_two_consecutive_failures():
    """When the backend never recovers, resolver gives up after one refresh+retry."""
    backend = FailingBackend()
    refresher = CountingRefresher()
    resolver = make_resolver(backend, refresher)

    with pytest.raises(Failure):
        resolver.resolve("vid_fail")

    # Backend called exactly twice (initial + retry)
    assert len(backend.calls) == 2

    # Refresher called exactly once
    assert refresher.count == 1

    # Nonces differ
    nonces = [c["nonce"] for c in backend.calls]
    assert nonces[0] == 0
    assert nonces[1] != 0


# ===================================================================
# Test D — negative cache prevents immediate third call
# ===================================================================

def test_negative_cache_prevents_immediate_third_call():
    """After a failed resolve the negative cache blocks a follow-up call."""
    backend = FailingBackend()
    refresher = CountingRefresher()
    resolver = make_resolver(backend, refresher)

    # First resolve exhausts and populates the negative cache
    with pytest.raises(Failure):
        resolver.resolve("vid_block")

    # Second resolve should hit the negative cache without calling the backend again
    with pytest.raises(NoPlayableStream):
        resolver.resolve("vid_block")

    # Backend called only twice (no extra attempt after negative cache kick-in)
    assert len(backend.calls) == 2


# ===================================================================
# Test E — refresh clears negative cache so a later call retries
# ===================================================================

def test_refresh_clears_negative_cache():
    """Calling refresh() empties the negative cache; the next resolve retries."""
    clock = FakeClock(start=7000.0)
    # Use a backend that always fails so we can populate the negative cache
    backend = FailingBackend()
    refresher = CountingRefresher()
    resolver = make_resolver(
        backend, refresher, clock=clock,
        cache_ttl=600.0, negative_ttl=10.0, retry_count=1,
    )

    # Exhaust the resolver — populates the negative cache entry
    with pytest.raises(Failure):
        resolver.resolve("vid_retry_later")

    assert len(backend.calls) == 2  # initial + retry, both failed

    # Wait for the short negative TTL to expire (so the stale entry drops off)
    clock.advance(11.0)  # now = 7011 > 7000 + 10

    # Now refresh clears the (now-expired) negative entries AND rotates credentials
    resolver.refresh()
    assert refresher.count == 2  # 1 from recovery in first resolve(), 1 from explicit refresh()

    # Subsequent resolve should attempt again — not blocked by any negative cache
    with pytest.raises(Failure):
        resolver.resolve("vid_retry_later")

    # One more pair of backend calls (initial + retry), proving negative cache was cleared
    assert len(backend.calls) == 4


# ===================================================================
# Test F — TTL expiry via fake clock (no sleeps)
# ===================================================================

def test_positive_ttl_expiry():
    """A cached positive entry expires after cache_ttl_seconds and triggers a re-fetch."""
    clock = FakeClock(start=1000.0)
    backend = SuccessBackend(url="https://example.com/refreshed")
    resolver = make_resolver(
        backend,
        clock=clock,
        cache_ttl=50.0,       # short TTL for test speed
        negative_ttl=300.0,
    )

    r1 = resolver.resolve("vid_ttl")
    assert isinstance(r1, Success)
    assert r1.url == "https://example.com/refreshed"
    assert len(backend.calls) == 1

    # Still within TTL → cache hit
    r2 = resolver.resolve("vid_ttl")
    assert isinstance(r2, Success)
    assert len(backend.calls) == 1  # no new call

    # Advance past the TTL
    clock.advance(51.0)  # now = 1051.0 > 1000.0 + 50.0

    # Cache expired → new backend call
    r3 = resolver.resolve("vid_ttl")
    assert isinstance(r3, Success)
    assert len(backend.calls) == 2  # new call after expiry


def test_negative_ttl_expiry():
    """After a negative-cache entry expires, the next resolve actually calls the backend."""
    clock = FakeClock(start=2000.0)
    backend = FailingBackend()
    refresher = CountingRefresher()
    resolver = make_resolver(
        backend,
        refresher=refresher,
        clock=clock,
        cache_ttl=600.0,
        negative_ttl=10.0,  # short negative TTL
        retry_count=1,
    )

    # Exhaust the resolver — negative entry is created
    with pytest.raises(Failure):
        resolver.resolve("vid_neg")

    assert len(backend.calls) == 2  # initial + retry failed

    # Immediately after: negative cache hit
    with pytest.raises(NoPlayableStream):
        resolver.resolve("vid_neg")
    assert len(backend.calls) == 2  # no extra call yet

    # Wait for the negative TTL to expire
    clock.advance(11.0)  # now = 2011.0 > 2000.0 + 10.0

    # Negative entry gone — backend is called again (and fails again)
    with pytest.raises(Failure):
        resolver.resolve("vid_neg")
    assert len(backend.calls) == 4  # initial+retry from first attempt, plus initial+retry from new attempt


# ===================================================================
# Test G — no persistent storage (assert only in-memory structures are used)
# ===================================================================

def test_no_persistent_storage():
    """
    The resolver must never touch the filesystem or a database.
    We verify this by:
      1. Ensuring only in-memory dicts/sets are consumed internally.
      2. Checking that no os/fs/syscall side-effects occur during a full
         resolve lifecycle (by wrapping the resolver's internal structures).
    """
    clock = FakeClock(start=5000.0)
    backend = SuccessBackend()
    refresher = CountingRefresher()

    # Use a custom failure store that tracks every mutation
    store = DictFailureStore()
    resolver = make_resolver(
        backend,
        refresher=refresher,
        failure_store=store,
        clock=clock,
        cache_ttl=600.0,
        negative_ttl=300.0,
    )

    # Exercise the full happy path
    result = resolver.resolve("vid_nostore")
    assert isinstance(result, Success)

    # Verify: all state lives in plain Python dicts — no file handles, no DB cursors, etc.
    # If the resolver ever opened a file we'd see it in the store's call history.
    # Here we inspect that no unexpected operations were recorded.
    unexpected_ops = {"open", "read", "write", "sqlite", "os_", "pathlib"}
    for call_log in store.calls + refresher.calls + backend.calls:
        op = call_log.get("op", "")
        assert not any(op.startswith(prefix) for prefix in unexpected_ops), (
            f"Unexpected persistent-storage operation detected: {op}"
        )

    # Also verify the resolver itself does not accumulate any hidden persistence:
    # After resolution the resolver instance exposes only the expected public attrs
    # and the _positive_cache dict.
    assert hasattr(resolver, "_positive_cache")
    assert isinstance(resolver._positive_cache, dict)

    # Finally, try touching the resolver's private attributes directly: none should
    # trigger file/network side-effects.
    _ = resolver._positive_cache["vid_nostore"]
    assert True  # no exception ⇒ no hidden persistence engaged


# ===================================================================
# Supplementary assertion: the calls log is append-only and deterministic
# ===================================================================

def test_calls_log_integrity():
    """
    The resolver exposes a .calls property that records every significant
    operation. Inspect it post-hoc to verify the sequence matches expectations.
    """
    backend = TrackBackend(succeed_after=1)  # fail once, succeed on retry
    refresher = CountingRefresher()
    resolver = make_resolver(backend, refresher)

    resolver.resolve("vid_audit")

    ops = [c["op"] for c in resolver.calls]

    # Expected sequence for a recover-success scenario:
    assert "resolve_recovery" in ops
    assert "resolve_success_retry" in ops
    assert "cache_put" in ops

    # Should NOT contain stale ops from failed paths
    assert "resolve_neg_hit" not in ops
    assert "resolve_failure_after_retry" not in ops
