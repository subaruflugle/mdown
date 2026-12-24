plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.subaruflugle.mdown"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.subaruflugle.mdown"
        minSdk = 24
        targetSdk = 34
        versionCode = 11
        versionName = "1.5.1"
        resourceConfigurations += listOf("ar", "en")
    }

    // The keystore in this repository is the app's own release key, kept in the repo so the
    // build can sign without extra setup. Passwords can be overridden from the environment.
    val storePath = System.getenv("SIGNING_STORE_FILE") ?: "keystore/mdown-release.jks"
    val storePass = System.getenv("SIGNING_STORE_PASSWORD") ?: "mdown2026"
    val aliasName = System.getenv("SIGNING_KEY_ALIAS") ?: "mdown"
    val keyPass = System.getenv("SIGNING_KEY_PASSWORD") ?: "mdown2026"
    val storeFileRef = rootProject.file(storePath)
    val signingReady = storeFileRef.exists()

    signingConfigs {
        if (signingReady) {
            create("release") {
                storeFile = storeFileRef
                storePassword = storePass
                keyAlias = aliasName
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (signingReady) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    // youtubedl-android runs python and ffmpeg from the app's native library directory,
    // so the .so files have to be extracted on install.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
