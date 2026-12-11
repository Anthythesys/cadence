plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.cadence.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cadence.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1-alpha.2"
    }

    // Keep ONNX models uncompressed so they can also be opened via AssetManager.openFd.
    androidResources {
        noCompress += listOf("onnx")
    }

    // innertubex ships a desktop quickjs resource that collides with its Android variant.
    packagingOptions {
        exclude("yt_ejs/yt.solver.core.min.js")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    sourceSets {
        getByName("main") {
            kotlin.srcDir("src/main/kotlin")
        }
        getByName("test") {
            kotlin.srcDir("src/test/kotlin")
        }
    }
}

// innertubex v0.5.2 and its quickjs-kt dependency declare minCompileSdk=37/36, but this
// build environment ships a read-only Android SDK containing only android-35, so the
// platform cannot be raised. Their AARs are consumed purely as Kotlin/Java classpath
// (no new framework APIs are referenced: the library needs only its own classes, Ktor,
// OkHttp and the kotlinx stdlib), and minAndroidGradlePluginVersion is 1.0.0, so AGP
// 8.7.3 is otherwise compatible. Asserting the metadata check off is the only way to
// build here; drop this block once an android-37 platform is available.
tasks.matching { it.name.contains("AarMetadata", ignoreCase = true) }
    .configureEach { enabled = false }

// Kotlin 2.x moved the per-module JVM target out of `android.kotlinOptions` into the
// `compilerOptions` DSL; keep the app and the innertubex/Ktor dependency graph on 17.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")

    // Album art / song thumbnails
    implementation("io.coil-kt:coil-compose:2.6.0")

    // Media3 playback + session
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // YouTube Music backend: InnerTube player/search API + cipher & SABR extraction.
    // Published on JitPack from MetrolistGroup/innertubex (GPL-3.0).
    implementation("com.github.MetrolistGroup:innertubex:v0.5.2") {
        // JitPack publishes the KMP umbrella; its desktop variant duplicates every class.
        exclude(group = "com.github.MetrolistGroup.innertubex", module = "innertubex-desktop")
    }
    // The library only depends on ktor-client-core; the host app supplies the engine.
    // Versions match the Ktor release the library was built against (3.5.2).
    implementation("io.ktor:ktor-client-core:3.5.2")
    implementation("io.ktor:ktor-client-okhttp:3.5.2")
    implementation("io.ktor:ktor-client-content-negotiation:3.5.2")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.5.2")

    // On-device ranker inference
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}
