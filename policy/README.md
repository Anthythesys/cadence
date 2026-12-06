# Policy Reference Implementation — ResilientStreamResolver

This directory contains a pure-Python reference implementation of the **ResilientStreamResolver** policy described in `docs/BUG_ANALYSIS.md`. It mirrors the Kotlin `ResilientStreamResolver` class in `android/app/src/main/kotlin/com/cadence/app/playback/ResilientStreamResolver.kt`.

## Files

| File | Purpose |
|---|---|
| `resolver.py` | Core implementation: `ResilientResolver`, result types (`Success`, `Failure`, `NoPlayableStream`, `CachedUrl`), and protocol definitions (`StreamBackend`, `CredentialRefresher`, `ClientFailureStore`, `Clock`). |
| `tests/test_resolver.py` | Pytest suite covering the seven acceptance criteria listed below. |
| `README.md` | This file. |

## Running Tests

```bash
cd policy
pytest -q tests
```

Only stdlib + `pytest` are required — no Android dependencies, no network access, no filesystem I/O beyond what pytest itself performs.

## What Is Tested (7 cases)

| # | Test function | Scenario |
|---|---|---|
| A | `test_fail_once_then_succeed` | Initial resolution fails, refresh is called once, retry uses a different nonce, backend is called twice, result is cached. |
| B | `test_second_resolve_is_cache_hit` | Second `resolve()` call hits the positive cache; zero extra backend calls. |
| C | `test_two_consecutive_failures` | Both initial and retry attempts fail → `Failure` raised; exactly one refresh; exactly two backend calls. |
| D | `test_negative_cache_prevents_immediate_third_call` | Negative cache entry blocks an immediate follow-up resolve without touching the backend. |
| E | `test_refresh_clears_negative_cache` | Calling `refresh()` clears the negative cache; subsequent resolve re-attempts against the backend. |
| F | `test_positive_ttl_expiry` + `test_negative_ttl_expiry` | TTL-based expiration works correctly via `FakeClock`; no real sleeps needed. |
| G | `test_no_persistent_storage` | Asserts the resolver only touches in-memory dicts; no `os.open`, DB cursors, or file writes occur during a full lifecycle. |

An additional helper test `test_calls_log_integrity` verifies the deterministic `.calls` log sequence.

## Mapping to Kotlin

Every type and method in this Python module has a direct counterpart in the Android codebase:

| Python | Kotlin location |
|---|---|
| `ResilientResolver.resolve()` | `ResilientStreamResolver.resolve()` |
| `ResilientResolver.refresh()` | `ResilientStreamResolver.refresh()` |
| `ResilientResolver.invalidate()` | `ResilientStreamResolver.invalidate()` |
| `StreamBackend.fetch()` | `StreamBackend.fetch()` |
| `CredentialRefresher.refresh()` | `CredentialRefresher.refresh()` |
| `DictFailureStore` | `ClientFailureStore` (in-memory LRU map in Kotlin) |
| `MonotonicClock` / `FakeClock` | `Clock` interface in Kotlin; `System.nanoTime()` at runtime |
| `Success` / `Failure` / `NoPlayableStream` | `Result.Success`, `Result.Failure`, `NoPlayableStream` sealed classes |

The intent is that the Python tests serve as an executable specification: whenever the Kotlin implementation drifts from the policy described here, the test suite should catch the divergence (when run in CI with a JVM target).
