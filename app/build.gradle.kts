plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.mora.nora"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mora.nora"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-mora.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            val ks = rootProject.file("keystore.properties")
            if (ks.exists()) {
                val p = java.util.Properties().apply { ks.inputStream().use { load(it) } }
                signingConfig = signingConfigs.create("mora") {
                    storeFile = rootProject.file(p.getProperty("storeFile"))
                    storePassword = p.getProperty("storePassword")
                    keyAlias = p.getProperty("keyAlias")
                    keyPassword = p.getProperty("keyPassword")
                }
            }
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("androidx.core:core-ktx:1.15.0") }
