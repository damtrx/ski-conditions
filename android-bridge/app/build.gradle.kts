plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
// Chat needs Firebase config; without it the app still builds and chat says "not set up".
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

android {
    namespace = "app.skibridge"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.snowslopedev"   // matches the Firebase app (google-services.json)
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "1.5.1"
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
}
