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
    compileSdk { version = release(37) { minorApiLevel = 2 } }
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
            // Mac emulator and Pixel are arm64; an x86_64 emulator (Windows) adds it via local.properties,
            // e.g. nlg.debug.abis=arm64-v8a,x86_64 (docs/49 DEV-18)
            val abis = localProps.getProperty("nlg.debug.abis")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ndk { abiFilters += abis?.takeIf { it.isNotEmpty() } ?: listOf("arm64-v8a") }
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
