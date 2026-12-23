plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.qc84.pocketsampler"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.qc84.pocketsampler"
        minSdk = 33 // Android 13, Quentin's phone
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }

    // Android only installs an update signed with the same key as before. That key
    // is never in this repository, which anyone can read. Without it, the app is
    // signed with this computer's own debug key.
    val key = file("pocketsampler.keystore")
    if (key.exists()) {
        signingConfigs.getByName("debug") {
            storeFile = key
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // The version to install: much smaller and faster than the debug one.
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        signingConfig = signingConfigs.getByName("debug")
    }

    buildFeatures.compose = true
    lint.warningsAsErrors = true
    // These two fail when Google publishes something new, not when we change something.
    lint.disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "OldTargetApi")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jflac:jflac-codec:1.5.2") // reads our FLAC files back
}
