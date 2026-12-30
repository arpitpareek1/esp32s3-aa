plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// One version for the app and the display firmware; "-PridecastVersion=x.y.z" overrides it for tests.
val ridecastVersion = (findProperty("ridecastVersion") as String?) ?: rootProject.file("../VERSION").readText().trim()

android {
    namespace = "com.motonav.link"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.motonav.aa"
        minSdk = 29
        targetSdk = 35
        versionCode = ridecastVersion.split(".").map { it.toInt() }.let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }
        versionName = ridecastVersion
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the key of the PC that builds it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    lint {
        // res/raw/aa_privkey is the publicly known head unit key Android Auto expects, not a secret of this project.
        disable += "PackagedPrivateKey"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Android Auto head unit link (AGPL-3.0 code ported from REau)
    implementation("com.google.protobuf:protobuf-java:4.33.6")
    implementation("org.conscrypt:conscrypt-android:2.6.1")
}
