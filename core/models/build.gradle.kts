// Downloadable models (docs/37): download, checksum and storage, without a dependency on core:media.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.nlg.core.models"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 29
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
