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
        versionCode = 24
        versionName = "1.7.2"
        resourceConfigurations += listOf("ar", "en")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    // The launch test opens the app on the JVM, so it needs the real resources.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipe Extractor uses java.time, which only exists from Android 8; the desugared
        // copies keep it working on the older phones this app still installs on.
        isCoreLibraryDesugaringEnabled = true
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
    // Reads YouTube links in-process, so the sheet no longer waits for the Python engine.
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    // ffmpeg and ffprobe are built by .github/workflows/build.yml and dropped into jniLibs as
    // libffmpeg.so and libffprobe.so; the old FFmpeg package was 30 MB on its own.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
}
