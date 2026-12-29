import java.util.Properties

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
        versionCode = 10
        versionName = "0.1.0-mora.10"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val ks = listOf(rootProject.file("keystore.properties"), file("keystore.properties"))
                .firstOrNull { it.exists() }
            if (ks != null) {
                val p = Properties().apply { ks.inputStream().use { load(it) } }
                val wanted = p.getProperty("storeFile")?.trim().orEmpty()
                val candidates = listOfNotNull(
                    wanted.takeIf { it.isNotEmpty() }?.let { rootProject.file(it) },
                    wanted.takeIf { it.isNotEmpty() }?.let { file(it) },
                    rootProject.file("mora-release.keystore"),
                    file("mora.keystore"),
                    rootProject.file("mora.keystore"),
                    file("mora-release.keystore")
                )
                val resolved = candidates.firstOrNull { it.exists() }
                    ?: throw GradleException(
                        "Keystore signing tidak ditemukan. Dicek: " +
                            candidates.joinToString { it.absolutePath }
                    )
                signingConfig = signingConfigs.create("mora") {
                    storeFile = resolved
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
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // ProxyController: extension proxy browser-only untuk WebView.
    implementation("androidx.webkit:webkit:1.14.0")
    // Mesin VPN WireGuard resmi (GoBackend + VpnService).
    implementation("com.wireguard.android:tunnel:1.0.20230706")
}
