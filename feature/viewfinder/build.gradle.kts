// Viewfinder: camera, controls, helper displays (docs/07).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.nlg.feature.viewfinder"

    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        // Sharing the APK only in the debug build; release (Google Play) hides the option.
        debug { buildConfigField("boolean", "SHARE_APK", "true") }
        release { buildConfigField("boolean", "SHARE_APK", "false") }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:camera"))
    implementation(project(":core:engine"))
    implementation(project(":core:presets"))
    implementation(project(":core:media"))
    implementation(project(":core:models"))  // depth model ready? (ModelStore)
    implementation(project(":core:settings"))
    implementation(project(":core:lookui"))  // look editing for the Factory presets (docs/15 §7)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.zxing.core)  // QR code for shared presets
    implementation(libs.camerax.camera2)  // QR-Scanner
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    testImplementation(libs.junit)
    testImplementation(libs.json)  // real org.json in JVM tests (LookMemoryTest)
    testImplementation(testFixtures(project(":core:media")))  // ResolvedLook (LookMemoryTest)
}
