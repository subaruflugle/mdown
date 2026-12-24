pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // NewPipe Extractor is published on JitPack only.
        maven("https://jitpack.io")
    }
}

rootProject.name = "MDOWN"
include(":app")
