// Settings (docs/09): model, storage (DataStore, versioned JSON), catalog for the settings page.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.nlg.core.settings"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 29
    }
    // LOCATION for AppFeatures: debug always on, release according to nlg.release.location from gradle.properties
    buildTypes {
        debug {
            buildConfigField("boolean", "LOCATION", "true")
        }
        release {
            buildConfigField("boolean", "LOCATION", providers.gradleProperty("nlg.release.location").get())
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.datastore)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
