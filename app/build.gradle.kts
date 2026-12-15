import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing (Play upload key): read from a properties file OUTSIDE the project (never in the repo).
// Default: ~/.android-keys/babyphone-upload.properties, override with -PbabyphoneSigning=<path> or env BABYPHONE_SIGNING.
// Keys: storeFile, storePassword, keyAlias, keyPassword. Without the file the release build stays unsigned.
val signingPropsFile = file(
    (findProperty("babyphoneSigning") as String?)
        ?: System.getenv("BABYPHONE_SIGNING")
        ?: "${System.getProperty("user.home")}/.android-keys/babyphone-upload.properties"
)
val signingProps = Properties().apply {
    if (signingPropsFile.exists()) signingPropsFile.inputStream().use { load(it) }
}
val releaseStoreFile: String? = signingProps.getProperty("storeFile")

android {
    namespace = "de.mohrin.babyphone"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.mohrin.babyphone"
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "0.3.0"

        ndk {
            // The emulators are x86_64; real phones are arm64 (older ones armeabi-v7a).
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias") ?: "upload"
                keyPassword = signingProps.getProperty("keyPassword") ?: storePassword
                storeType = "pkcs12"
            }
        }
    }

    buildTypes {
        release {
            if (releaseStoreFile != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // android.util.Log etc. return defaults in JVM tests (the loopback signaling test logs).
        unitTests.isReturnDefaultValues = true
    }

    androidResources {
        generateLocaleConfig = true
    }

    packaging {
        jniLibs {
            // Store native libs uncompressed and page-aligned (needed for 16 KB page size devices).
            useLegacyPackaging = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.webrtc)

    testImplementation(libs.junit)
    // Real org.json for JVM unit tests (android.jar only contains stubs).
    testImplementation(libs.org.json)
}
