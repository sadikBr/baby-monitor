plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.babycam"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.babycam"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    androidResources { noCompress += "tflite" }

    // Personal signing key committed on purpose so every GitHub build can be
    // installed over the previous one without losing settings. Keep the repo private.
    signingConfigs {
        create("personal") {
            storeFile = file("babycam.keystore")
            storePassword = "babycam"
            keyAlias = "babycam"
            keyPassword = "babycam"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("personal")
        }
        debug {
            signingConfig = signingConfigs.getByName("personal")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions.unitTests.all {
        it.systemProperty("nv.input", System.getProperty("nv.input") ?: "")
        it.systemProperty("nv.w", System.getProperty("nv.w") ?: "0")
        it.systemProperty("nv.h", System.getProperty("nv.h") ?: "0")
    }
}

dependencies {
    val camerax = "1.3.4"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.webkit:webkit:1.11.0")
    // On-device AI: YAMNet sound recognition and ML Kit face/eye detection (no internet needed)
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("com.google.mlkit:face-detection:16.1.7")
    testImplementation("junit:junit:4.13.2")
}
