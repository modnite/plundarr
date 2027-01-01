plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "dev.arrhub"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.arrhub"
        minSdk = 26
        targetSdk = 35
        versionCode = 69
        versionName = "2.0.13"
        // Phones, TVs and emulators; no device runs the 32-bit PC libraries.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Release key: set plundarr.storeFile/storePassword/keyAlias/keyPassword in ~/.gradle/gradle.properties
    // (never in this repo). Without them, release builds fall back to the local debug key.
    val releaseStore = (findProperty("plundarr.storeFile") as String?)?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (releaseStore != null) create("release") {
            storeFile = releaseStore
            storePassword = findProperty("plundarr.storePassword") as String?
            keyAlias = findProperty("plundarr.keyAlias") as String?
            keyPassword = findProperty("plundarr.keyPassword") as String?
        }
    }

    buildTypes {
        // The main build for phone and TV: R8-optimised (much faster on slow TVs), names kept for readable
        // crash logs. Signed with the release key when one is configured, otherwise the debug key.
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro", "proguard-app.pro")
        }
        // Installs beside the main app as "Plundarr Preview", for trying UI changes before they ship.
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preview"
            matchingFallbacks += listOf("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17"; freeCompilerArgs += "-Xskip-metadata-version-check" }
    buildFeatures { compose = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    // Installs Compose's built-in startup/scroll profiles on sideloaded installs (big win on slow TVs).
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Phone-to-TV sync: QR code on the TV (ZXing), Google's scanner on the phone (no camera permission).
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")

    // Login / credential storage (owned by the login thread, dev.arrhub.auth)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Background checks for notifications
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Optional Jellyfin in-app playback (dev.arrhub.jellyfin)
    val media3 = "1.9.3"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    // Styled subtitles, drawn by libass (MIT and ISC, see README). Without its newer Kotlin library, which this compiler can't read.
    implementation("io.github.peerless2012:ass-kt:0.5.1") { isTransitive = false }
    // Dolby and DTS sound on phones without a decoder for it. Built by Jellyfin, under the GPL 3 (see README).
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")
    // Chromecast for the Jellyfin player (cast button needs AppCompat + MediaRouter)
    implementation("androidx.media3:media3-cast:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    testImplementation("junit:junit:4.13.2")
}
