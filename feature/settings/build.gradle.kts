// Settings (docs/09).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.nlg.feature.settings"

    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 29
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Release privacy texts: no internet in release; without location (nlg.release.location) they replace the texts from main
    sourceSets.getByName("release") {
        val location = providers.gradleProperty("nlg.release.location").get().toBoolean()
        res.setSrcDirs(listOfNotNull("src/release/res", "src/releaseNoLocation/res".takeUnless { location }))
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:settings"))
    implementation(project(":core:engine"))  // EngineFeatures
    implementation(project(":core:models"))  // downloadable depth model (ModelStore)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
}
