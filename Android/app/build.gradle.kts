import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing: read from a private file outside the repo (never committed).
// Without it, release builds fall back to the debug key.
val uploadSigning = Properties().apply {
    val f = file(System.getProperty("user.home") + "/.tomomix/signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val hasUploadKey = !uploadSigning.getProperty("storePassword").isNullOrBlank()

android {
    namespace = "com.fluorescente.tomomix"
    compileSdk = 37
    compileSdkMinor = 1

    // English + Spanish: lists the app in Android 13+'s per-app language setting.
    androidResources { generateLocaleConfig = true }

    defaultConfig {
        applicationId = "com.fluorescente.tomomix"
        minSdk = 29
        targetSdk = 37
        // Advance the Android build code for Play uploads. Match the iOS version for shared releases.
        versionCode = 46
        versionName = "1.17"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=none")
                cFlags += listOf("-O3", "-fno-strict-aliasing")
            }
        }
    }

    signingConfigs {
        if (hasUploadKey) create("upload") {
            storeFile = file(uploadSigning.getProperty("storeFile"))
            storePassword = uploadSigning.getProperty("storePassword")
            keyAlias = uploadSigning.getProperty("keyAlias")
            keyPassword = uploadSigning.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            // Same optimized C as release: the cores' hot loops must never
            // run unoptimized, or a slow phone misses its 60 Hz deadline.
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (hasUploadKey) "upload" else "debug")
        }
    }

    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    buildFeatures { compose = true; buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging { jniLibs { useLegacyPackaging = false } }

    // Sync's two-device tests run the real Sync code on the computer against a local server
    // (SyncTwoDeviceTest). Android's own calls in it return defaults there instead of failing.
    testOptions { unitTests.isReturnDefaultValues = true }
}



dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    // Half-open foldables: where the fold is (ui/Fold.kt).
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.glance:glance-material3:1.2.0")
    implementation("androidx.media3:media3-transformer:1.11.2")
    implementation("androidx.media3:media3-common:1.11.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
    implementation("com.google.android.gms:play-services-nearby:19.5.1")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.android.billingclient:billing-ktx:9.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    // Draws the friend link's QR code (Friends).
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")

    // The app has no fragments itself: Google Play services (nearby, billing) asks for the 2019
    // version, which Google Play reports as outdated. This only raises the version they get.
    constraints {
        implementation("androidx.fragment:fragment:1.9.2")
    }
}
