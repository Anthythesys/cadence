pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // innertubex (YouTube Music InnerTube extractor) is published on JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "cadence"
include(":app")
