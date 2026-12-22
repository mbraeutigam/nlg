// Blocks of look editing (look card, tabs, controls, film picker, lenses), shared by Presets Factory
// and development space (docs/15 §7, docs/34 §4).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

// Own cards of the modules (Plan 5b, task 7): every folder modules/<id>/ui becomes a source folder, computed
// once here; a new module needs no change here. lab/tools/gen_modules.py checks the rules, the cards are called
// through the generated dispatcher gen/ModuleOwnCards.kt.
val moduleUiDirs: List<File> = rootDir.resolve("modules").listFiles().orEmpty()
    .map { it.resolve("ui") }.filter { it.isDirectory }.sortedBy { it.path }

android {
    namespace = "app.nlg.core.lookui"
    sourceSets.getByName("main") { moduleUiDirs.forEach { kotlin.srcDir(it) } }

    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 29
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:media"))
    implementation(project(":core:presets"))
    implementation(project(":core:engine"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    testImplementation(libs.junit)
    testImplementation(libs.json)  // real org.json in JVM tests (EffectRecipesTest reads the starter recipes)
}
