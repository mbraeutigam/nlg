// Preset library, schema query and recipes as Kotlin models for the C++ core (docs/12 §3).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.nlg.core.presets"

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
    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(project(":core:engine"))  // tests only: RecipeV1Test checks the migration up to FilmSettings (RecipeSettings.fromNamed)
}
