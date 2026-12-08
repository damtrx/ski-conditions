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
        versionCode = 56
        versionName = "0.3.8"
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
}

dependencies {
    implementation("org.osmdroid:osmdroid-android:6.1.18")
    implementation("com.mapbox.maps:android-ndk27:11.36.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
