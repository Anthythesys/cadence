# Cadence resolver core in Blood

Experimental hybrid port: the resilience policy from `../policy/resolver.py`
(and `ResilientStreamResolver.kt`) rewritten in [Blood](https://blood-lang.org/),
with a JNI bridge for the existing Kotlin/Android app.

## Layout

- `core/` — pure policy (`caps: []`): `Resolver`, the four effect services
  (`StreamBackend`, `CredentialRefresher`, `ClientFailureStore`, `Clock`),
  deterministic test doubles, 10 behavioral/property tests and 2 model-checking
  proofs (`pkg/verify`).
- `jni/` — Android JNI bridge. `jni.blood` is `pkg/jni` from `anomalyco/blood`
  (MIT, vendored because Blood's `std.Unsafe` is restricted to local packages
  declaring `ffi`). `bridge.blood` exports `Java_com_cadence_app_playback_BloodResolverNative_*`.

Because `core` declares `caps: []`, the compiler guarantees that no resolved
stream URL can be written to disk, opened over the network, or sent via FFI.
All TLS, HTTP, WebView PoToken and Android platform authority stays on the
Kotlin side and crosses the four effect services.

## Verify

```sh
export PATH="$HOME/.blood/bin:$PATH"
blood check && blood lint && blood test
```

## Build the Android library

Requires Android NDK API 28+ (`ANDROID_NDK_HOME`):

```sh
ANDROID_NDK_HOME=/path/to/ndk \
  blood build cadence_resolver_jni.native_create --emit cdylib --target android-arm64 \
  -o libcadence_resolver_jni.so
```

Copy `libcadence_resolver_jni.so` to
`android/app/src/main/jniLibs/arm64-v8a/libcadence_resolver_jni.so`.

## JNI contract

`com.cadence.app.playback.BloodResolverHost` (Kotlin, static methods):

| Java signature | Purpose |
|---|---|
| `static long nowMs()` | `SystemClock.elapsedRealtime()` |
| `static byte[] fetch(byte[] videoIdUtf8, long nonce)` | returns URL UTF-8 bytes, or `null` for `NoPlayableStream` |
| `static void refresh()` | rotates visitor-data / PoToken / client credentials |
| `static boolean negativeGet(byte[] videoIdUtf8, long nowMs)` | short-TTL negative cache lookup |
| `static void negativePut(byte[] videoIdUtf8, long expiresAtMs)` | negative cache put |
| `static void negativeClear()` | clears all negative entries |

`com.cadence.app.playback.BloodResolverNative` (Kotlin, external methods):

- `create(cacheTtlMs: Long, negativeTtlMs: Long): Long` — opaque handle, `0` on failure
- `resolve(handle: Long, videoId: ByteArray): ByteArray` — `[status:u8][len:u32 le][utf8 payload]`
  where status `0` = URL, `1` = `NoPlayableStream` (reason), `2` = `Failure` (cause),
  `3` = JNI error, `4` = invalid handle
- `destroy(handle: Long)` — frees the in-memory resolver state

Toolchain: Blood 0.0.26. Blood is early pre-alpha; this is an experiment, not
a production dependency.
