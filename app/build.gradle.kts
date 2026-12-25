import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}

fun releaseSigningValue(propKey: String, envKey: String): String? =
    keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

val releaseStorePath = releaseSigningValue("storeFile", "RELEASE_STORE_FILE")
val hasReleaseSigning = releaseStorePath != null

android {
    namespace = "com.antigravity.remoteapp"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.antigravity.remoteapp"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "0.2.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath!!)
                storePassword = releaseSigningValue("storePassword", "RELEASE_STORE_PASSWORD")
                keyAlias = releaseSigningValue("keyAlias", "RELEASE_KEY_ALIAS")
                keyPassword = releaseSigningValue("keyPassword", "RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.12.1")
    // Offline QR scanning for official Antigravity pairing QR codes (no GMS required).
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    // Optional FCM push (runtime-initialized only when assets/fcm-config.json is supplied).
    implementation("com.google.firebase:firebase-messaging:24.1.2")
    // Biometric / device-credential gate before opening the remote terminal.
    implementation("androidx.biometric:biometric:1.1.0")
    // Test-only: reuse JUnit 4 bundled with the local Gradle distribution for offline unit tests.
    testImplementation(
        files(
            gradle.gradleHomeDir!!.resolve("lib/junit-4.13.2.jar"),
            gradle.gradleHomeDir!!.resolve("lib/hamcrest-core-1.3.jar")
        )
    )
}
