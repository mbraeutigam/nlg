import java.util.Properties
import java.util.zip.ZipFile
// Android app: launch, navigation, permissions (docs/12 §3).
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Local settings (not in the repo): nlg.debug.abis
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
// Signing of the release build: credentials of the upload key live only locally in keystore.properties
// (not in the repo; template keystore.properties.example). If the file is missing, the release build stays unsigned.
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.nlg"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    // Like core:engine: without the matching NDK, Gradle does not strip the native libraries (debug symbols, APK >300 MB)
    ndkVersion = "30.0.16248370"
    defaultConfig {
        applicationId = "de.mb.nlg" // fixed on 2026-11-02 (docs/12 §8); immutable after the first release
        minSdk = 29
        targetSdk = 37
        versionCode = 1  // increase on every release (F-Droid reads it from the tag)
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["listener"] = "app.nlg.FreshLookListener"  // remembered look is fresh for each test (docs/22)
    }
    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".dev"  // de.mb.nlg.dev: debug and release can be installed side by side
            // arm64 only (Mac emulator, Pixel); an x86_64 emulator (Windows) adds it via local.properties,
            // e.g. nlg.debug.abis=arm64-v8a,x86_64 (docs/49 DEV-18, as in core/engine)
            val abis = localProps.getProperty("nlg.debug.abis")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ndk { abiFilters += abis?.takeIf { it.isNotEmpty() } ?: listOf("arm64-v8a") }
        }
        release {
            ndk {
                abiFilters += "arm64-v8a"  // the store needs only arm64
                debugSymbolLevel = "SYMBOL_TABLE"  // native symbol table for crash analysis
            }
            signingConfig = signingConfigs.findByName("release")
            // R8: shrink code and remove unused resources (APK size); rules in proguard-rules.pro
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    // Release without location: manifest that removes the location permissions
    if (!providers.gradleProperty("nlg.release.location").get().toBoolean())
        sourceSets.getByName("release").manifest.srcFile("src/releaseNoLocation/AndroidManifest.xml")
    // No dependency metadata block in the APK and bundle (encrypted with Google's key; F-Droid and reproducible builds)
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    // Generate languages for the system app language choice (Android 13+) from the values-* folders;
    // the default (values/) is English, see res/resources.properties.
    androidResources {
        generateLocaleConfig = true
    }
    // Test images for instrumented tests (real emulator capture), without a copy in the repo
    sourceSets["androidTest"].assets.directories.add("../lab/data/test")
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:engine"))
    // :core:camera and :core:lookui are used only by app/src/androidTest, not by app/src/main
    androidTestImplementation(project(":core:camera"))
    implementation(project(":core:presets"))
    implementation(project(":core:media"))
    implementation(project(":core:settings"))
    androidTestImplementation(project(":core:lookui"))
    implementation(project(":feature:viewfinder"))
    implementation(project(":feature:gallery"))
    implementation(project(":feature:darkroom"))
    implementation(project(":feature:settings"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.zxing.core)  // read the QR code of a shared recipe
    debugImplementation(libs.compose.ui.test.manifest)
}

// --- Libraries and licenses for "Über NLG" (About NLG) ---------------------------------------------------------
// The build writes all libraries that are in the app (including indirect ones), with version and license, to
// assets/licenses/libraries.json. A library without a known license aborts the build: check the license and add it
// below (group prefix → SPDX identifier, text under src/main/assets/licenses/).
abstract class LicenseListTask : DefaultTask() {
    @get:Input abstract val artifacts: ListProperty<String>
    /** Class jars of the libraries: their NOTICE files (Apache-2.0 §4d) go to licenses/notices.txt. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val jars: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    /** List the depth model: only in builds with bokeh (release without). */
    @get:Input abstract val depthModel: Property<Boolean>

    /**
     * Parts that do not come via Maven (docs/36 C3): statically linked JPEG XL encoder with its sublibraries, the
     * JPEG parts based on libjpeg, the C++ runtime of the NDK and the models. License text per entry under src/main/assets/licenses/<file>.
     */
    private val bundled = listOf(
        """{"group":"JPEG XL (nativ)","name":"libjxl","version":"0.11.1","license":"BSD-3-Clause","file":"libjxl.txt","note":"PATENTS"}""",
        """{"group":"JPEG XL (nativ)","name":"highway","version":"457c891","license":"BSD-3-Clause","file":"highway.txt"}""",
        """{"group":"JPEG XL (nativ)","name":"skcms","version":"42030a7","license":"BSD-3-Clause","file":"skcms.txt"}""",
        """{"group":"JPEG XL (nativ)","name":"brotli","version":"36533a8","license":"MIT","file":"brotli.txt"}""",
        // Own JPEG code of the engine with parts based on libjpeg (IDCT, tables): the IJG license requires this sentence
        """{"group":"JPEG (nativ)","name":"libjpeg, Independent JPEG Group","version":"Teile","license":"IJG","note":"This software is based in part on the work of the Independent JPEG Group."}""",
        // C++ runtime from the NDK (libc++_shared.so, ANDROID_STL=c++_shared)
        """{"group":"C++-Laufzeit (nativ)","name":"libc++ (LLVM)","version":"NDK r30","license":"Apache-2.0","file":"libcxx.txt","note":"mit LLVM-Ausnahmen"}""",
        """{"group":"Model (depth, optional download)","name":"Depth Anything V2 Small","version":"vits, int8","license":"Apache-2.0","note":"github.com/DepthAnything/Depth-Anything-V2"}""",
    )

    private val licenses = listOf(
        "androidx." to "Apache-2.0",
        "org.jetbrains.kotlin" to "Apache-2.0",   // Kotlin, kotlinx (coroutines, serialization)
        "org.jetbrains:annotations" to "Apache-2.0",
        "org.jspecify" to "Apache-2.0",
        "com.google.guava:listenablefuture" to "Apache-2.0",
        "com.google.ai.edge.litert" to "Apache-2.0",  // LiteRT, depth model (debug only, DepthEstimator.kt)
        "com.google.zxing" to "Apache-2.0",  // QR code for shared presets (docs/15 §6)
        "com.google.auto.value:auto-value-annotations" to "Apache-2.0",  // via CameraX (QR scanner)
        "javax.inject" to "Apache-2.0",
        // Via CameraX 1.7 (camera-view → camera-video → Media3, Guava; camera2-pipe → Dagger)
        "com.google.guava" to "Apache-2.0",
        "com.google.code.findbugs:jsr305" to "Apache-2.0",
        "com.google.errorprone:error_prone_annotations" to "Apache-2.0",
        "com.google.j2objc:j2objc-annotations" to "Apache-2.0",
        "com.google.dagger:dagger" to "Apache-2.0",
        "jakarta.inject" to "Apache-2.0",
        "com.squareup.okio" to "Apache-2.0",  // also via DataStore 1.3
        "org.checkerframework:checker-qual" to "MIT",  // text: assets/licenses/mit.txt (only MIT library from Maven)
    )

    @TaskAction
    fun write() {
        val rows = artifacts.get().distinct().sorted().map { id ->
            val (group, name, version) = id.split(":")
            val license = licenses.firstOrNull { (prefix, _) -> "$group:$name".startsWith(prefix) }?.second
                ?: throw GradleException("Unknown license for $id – add it in app/build.gradle.kts")
            """{"group":"$group","name":"$name","version":"$version","license":"$license"}"""
        }
        val dir = outputDir.get().asFile.resolve("licenses").apply { mkdirs() }
        val nl = "\n"
        val shipped = if (depthModel.get()) bundled else bundled.filterNot { "Depth Anything" in it }
        dir.resolve("libraries.json").writeText((rows + shipped).joinToString(",$nl", "[$nl", "$nl]$nl"))
        // NOTICE files of the libraries; identical texts only once, with all libraries that bring them
        val noticeRx = Regex("(?i)META-INF/(.*/)?NOTICE(\\..*)?")
        val notices = linkedMapOf<String, MutableList<String>>()
        for (jar in jars.files.filter { it.isFile && it.extension == "jar" }.sortedBy { it.name }) {
            runCatching {
                ZipFile(jar).use { z ->
                    z.entries().asSequence().filter { !it.isDirectory && noticeRx.matches(it.name) }.forEach { e ->
                        val text = z.getInputStream(e).readBytes().decodeToString().trim()
                        notices.getOrPut(text) { mutableListOf() }.add(jar.nameWithoutExtension)
                    }
                }
            }
        }
        dir.resolve("notices.txt").writeText(notices.entries.joinToString("$nl$nl") { (text, from) ->
            "== " + from.distinct().joinToString() + " ==$nl$text" })
    }
}

fun moduleIds(root: ResolvedComponentResult): List<String> {
    val seen = mutableSetOf<ResolvedComponentResult>()
    val out = mutableListOf<String>()
    fun walk(c: ResolvedComponentResult) {
        if (!seen.add(c)) return
        (c.id as? ModuleComponentIdentifier)?.let { out += "${it.group}:${it.module}:${it.version}" }
        c.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { walk(it.selected) }
    }
    walk(root)
    return out
}

androidComponents {
    onVariants { variant ->
        val task = tasks.register<LicenseListTask>("${variant.name}LicenseList") {
            depthModel.set(variant.buildType == "debug")
            val classpath = configurations.named("${variant.name}RuntimeClasspath")
            artifacts.set(classpath.flatMap { it.incoming.resolutionResult.rootComponent }.map(::moduleIds))
            jars.from(classpath.map { c ->
                c.incoming.artifactView {
                    attributes { attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar") }
                }.files
            })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, LicenseListTask::outputDir)
        // Release without bokeh (EngineFeatures.BOKEH): the native LiteRT libraries never ran there but cost
        // ≈ 7 MB of the APK (audit 2026-11-24)
        if (variant.buildType == "release") variant.packaging.jniLibs.excludes.add("**/libtensorflowlite*.so")
    }
}
