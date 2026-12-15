import java.util.Properties

plugins {
    // AGP 9 has built-in Kotlin support, so no kotlin-android plugin here.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Optional release signing. CI writes keystore.properties + the keystore file;
// when they are absent the release build falls back to the debug signing key so
// the workflow still produces an installable APK.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val hasReleaseSigning = keystoreProps.getProperty("storeFile")?.let { rootProject.file(it).exists() } == true

android {
    namespace = "com.botwhatsapp.app"
    // The current AndroidX/Compose line requires API 37. Minor SDK versions are
    // now a thing: the installed platform is android-37.2, which AGP selects
    // only when the minor level is stated explicitly.
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.botwhatsapp.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // The gomobile AAR is built for 64-bit ARM only (real phones).
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        // CI generates a throwaway debug key on every run, so each build would
        // be a different app and Android would refuse to update over the last
        // one. Sign with a fixed key committed to the repo instead. It is not
        // a secret: it only has to be the same key every time.
        getByName("debug") {
            storeFile = rootProject.file("signing/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    // Native WhatsApp bridge (Go + whatsmeow), produced by `gomobile bind`.
    implementation(files("libs/bridge.aar"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core)
    implementation(libs.okhttp)
    implementation(libs.ytdlp.android)
    // ffmpeg as a library, not a binary: no subprocess, so none of the
    // execute-from-app-storage restrictions of modern Android apply.
    implementation(libs.ffmpeg.kit)
}
