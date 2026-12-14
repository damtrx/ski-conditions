plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
// Chat needs Firebase config; without it the app still builds and chat says "not set up".
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

android {
    namespace = "app.snowslopedev"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.snowslopedev"   // matches the Firebase app (google-services.json)
        minSdk = 26
        targetSdk = 34
        versionCode = 198
        versionName = "0.4.41"
        // Mapbox ships native code per CPU; phones are ARM, so leave out the x86 emulator builds (smaller APK)
        // Mapbox public token comes from the CI variable MAPBOX_TOKEN (never committed: the repo is public)
        buildConfigField("String", "KLIPY_KEY", "\"" + (System.getenv("KLIPY_KEY") ?: "") + "\"")
        buildConfigField("String", "MAPBOX_TOKEN", "\"" + (System.getenv("MAPBOX_TOKEN") ?: "") + "\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    // One fixed key, so updates install over each other and Firebase/Google sign-in know the app (SHA-1 in Firebase).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
}

dependencies {
    implementation("org.osmdroid:osmdroid-android:6.1.18")
    implementation("com.mapbox.maps:android-ndk27:11.36.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("com.google.android.material:material:1.12.0")   // Material 3 components (buttons, switches, bottom sheets)
    implementation("androidx.activity:activity-ktx:1.9.3")   // Mapbox MapView needs a LifecycleOwner host
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-storage")
    // in-app camera for chat (CameraX; 1.3.x works with compileSdk 34)
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-video:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.guava:guava:33.0.0-android")   // ListenableFuture for CameraX
    // chat videos play inside the app (streams from Firebase Storage)
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("com.google.firebase:firebase-messaging")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
