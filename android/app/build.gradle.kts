import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "com.flipcover.flip_cover_hub"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    buildFeatures {
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.flipcover.flip_cover_hub"
        minSdk = 26
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    // Real phones only (32/64-bit ARM). ML Kit also ships an x86_64 (emulator) library
    // that added ~12 MB to every download.
    packaging {
        jniLibs {
            excludes += listOf("lib/x86_64/**", "lib/x86/**")
            // Store native libraries compressed: a much smaller download (WebRTC + ML Kit),
            // extracted once at install time.
            useLegacyPackaging = true
        }
    }

    // The release lint pass runs out of memory on the build PC (Metaspace OOM); skip it.
    lint {
        checkReleaseBuilds = false
    }

    val keystoreProperties = Properties()
    val keystorePropertiesFile = rootProject.file("key.properties")
    val hasReleaseKey = keystorePropertiesFile.exists()
    if (hasReleaseKey) {
        FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    val cameraxVersion = "1.7.0"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-video:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("androidx.camera:camera-extensions:$cameraxVersion")
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    // Day pack: cuts the moments with people out of the day and re-encodes them (HEVC).
    implementation("androidx.media3:media3-transformer:1.9.0")
    // GPU overlay used to burn the date/time stamp into recorded video.
    implementation("androidx.camera:camera-effects:$cameraxVersion")
    // Google account authorization for Drive uploads (drive.file scope only).
    implementation("com.google.android.gms:play-services-auth:21.6.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")

    val shizukuVersion = "13.1.5"
    implementation("dev.rikka.shizuku:api:$shizukuVersion")
    implementation("dev.rikka.shizuku:provider:$shizukuVersion")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.mlkit:object-detection:17.0.2")
    // v1.10 on-device AI: person detector (EfficientDet-Lite0 in assets/models) and
    // the face finder for "best face shot". Both run only after the motion grid fires.
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("com.google.mlkit:face-detection:16.1.7")
    // Live view: WebRTC (prebuilt libwebrtc). Loaded only when a viewer connects.
    implementation("io.getstream:stream-webrtc-android:1.3.10")
}
