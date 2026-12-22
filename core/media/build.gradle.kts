// MediaStore, DNG, Sidecar/XMP, Export (docs/09, 12 §3).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.nlg.core.media"

    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Shared test source ResolvedLook (snapshot of the engine inputs), also for feature:viewfinder
    testFixtures { enable = true }
}

dependencies {
    implementation(project(":core:engine"))
    implementation(project(":core:presets"))
    implementation(project(":core:settings"))
    implementation(project(":core:models"))  // depth model (ModelStore)
    implementation(libs.kotlinx.coroutines.android)
    // LiteRT only in debug: release has no bokeh and uses the stub src/release/.../DepthEstimator.kt (audit finding 18)
    debugImplementation(libs.litert)  // depth model, downloaded later (src/debug/.../DepthEstimator.kt)
    debugImplementation(libs.litert.gpu)  // GPU delegate (viewfinder; fallback CPU)
    debugImplementation(libs.litert.gpu.api)  // API of the GPU delegate, required by litert-gpu
    testFixturesImplementation(project(":core:engine"))
    testFixturesImplementation(project(":core:presets"))
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
