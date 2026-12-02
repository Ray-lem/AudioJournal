plugins {
    id("com.android.application") version "9.2.0"
}

android {
    namespace = "local.audiojournal"
    compileSdk = 36
    defaultConfig {
        applicationId = "local.audiojournal"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "1.8.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
}
