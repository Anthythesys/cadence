plugins {
    id("com.android.application") version "8.7.3" apply false
    // Kotlin must be >= the version innertubex v0.5.2 was compiled with (2.4.10): its
    // class files carry newer metadata than a 2.0.21 compiler can read, and the public
    // API exposes kotlin.time.Instant / kotlin.concurrent.atomics from the 2.1+ stdlib.
    id("org.jetbrains.kotlin.android") version "2.4.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.10" apply false
}
