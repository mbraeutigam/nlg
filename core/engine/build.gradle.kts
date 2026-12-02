// Kotlin side of the engine: JNI bridge, handles, lifecycle. Builds the C++ engine from /engine (docs/12 §3–4).
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.nlg.core.engine"
    compileSdk = 37
    ndkVersion = "30.0.16248370" // NDK r30 (LTS), docs/12 §2
    localProps.getProperty("nlg.ndk.dir")?.let { ndkPath = it }
    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }
    // Bokeh only in the debug build: release lacks code, shaders and UI (release in the USA)
    buildTypes {
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }  // x86_64 for the emulator
            buildConfigField("boolean", "BOKEH", "true")
            externalNativeBuild { cmake { arguments += "-DNLG_BOKEH=ON" } }
        }
        release {
            ndk { abiFilters += "arm64-v8a" }  // the store only needs arm64
            buildConfigField("boolean", "BOKEH", "false")
            externalNativeBuild { cmake { arguments += "-DNLG_BOKEH=OFF" } }
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    externalNativeBuild {
        cmake {
            path = file("../../engine/CMakeLists.txt")
            version = "4.1.2"
        }
    }
}

dependencies {
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
