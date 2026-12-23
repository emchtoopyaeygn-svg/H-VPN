plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.maymi.hvpn"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.maymi.hvpn"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        // Htoo's Redmi Note 15 Pro+ is arm64; avoid bundling three unused native runtimes.
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    buildTypes { release { isMinifyEnabled = false } }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // sing-box native engine (VLESS, VMess, TLS and Reality support)
    implementation("com.github.singbox-android:libbox:1.14.10")
    // Retained temporarily until the libbox service migration is complete.
    implementation("com.wireguard.android:tunnel:1.0.20230706")
}
