plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.anointing.agentic"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.anointing.agentic"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.$versionCode"
        // Oracle proxy config is injected at build time from Actions secrets.
        buildConfigField("String", "PROXY_HOST", "\"${System.getenv("AGENTIC_PROXY_HOST") ?: ""}\"")
        buildConfigField("String", "PROXY_TOKEN", "\"${System.getenv("AGENTIC_PROXY_TOKEN") ?: ""}\"")
        buildConfigField("String", "SIGNING_SHA1", "\"${System.getenv("AGENTIC_SHA1") ?: ""}\"")
        buildConfigField("String", "PROXY_FINGERPRINT", "\"${System.getenv("AGENTIC_PROXY_FINGERPRINT") ?: ""}\"")
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        getByName("debug") {
            val shared = rootProject.file("signing/agentic.keystore")
            if (shared.exists()) storeFile = shared
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
