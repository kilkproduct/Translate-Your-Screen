import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    // AGP 9 compiles Kotlin with its built-in toolchain; the external
    // org.jetbrains.kotlin.android plugin cannot apply against AGP 9.
    id("org.jetbrains.kotlin.plugin.compose")
}

val rustAbiTargets = linkedMapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "x86_64" to "x86_64-linux-android",
)

android {
    namespace = "com.translatescreen"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.translatescreen"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        // CI supplies a public source revision, not an installation identifier.
        val revision = providers.environmentVariable("GITHUB_SHA").orElse("local").get()
        buildConfigField("String", "BUILD_REVISION", "\"${revision.takeIf { it.matches(Regex("[0-9a-fA-F]{7,40}")) } ?: "local"}\"")
        // Keep the native + ONNX Runtime payload to the ABIs this app ships.
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Restored from the pre-toolchain-upgrade script (dropped by e6a0c70);
        // PackManager resolves BuildConfig.PACK_RELEASES_API.
        buildConfigField(
            "String",
            "PACK_RELEASES_API",
            "\"https://api.github.com/repos/kilkproduct/Translate-Your-Screen/releases\"",
        )
    }

    buildTypes {
        debug {
            // Default debug signing: AGP auto-generates ~/.android/debug.keystore.
            // An explicit storeFile broke CI (validateSigningDebug: no keystore).
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    ndkVersion = "27.2.12479018"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // The Rust engine dlopens libonnxruntime.so by absolute path from
            // nativeLibraryDir (File.exists() gates engine creation, pack
            // probes and every translate call). extractNativeLibs=false would
            // leave that directory empty because the libs stay inside the APK,
            // so JNI extraction stays on.
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = true
        checkDependencies = false
    }

    testOptions {
        unitTests.all {
            // Forwarded from the Gradle JVM (-Dmarian.model.dir=... and
            // -Dmarian.benchmark.output=...), which the CI workflow sets after
            // downloading the model release archive.
            it.systemProperty("marian.model.dir", System.getProperty("marian.model.dir") ?: "")
            it.systemProperty("marian.benchmark.output", System.getProperty("marian.benchmark.output") ?: "")
            it.testLogging {
                events("failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                showExceptions = true
                showCauses = true
                showStackTraces = true
                showStandardStreams = true
            }
        }
    }

    sourceSets {
        getByName("main").jniLibs.directories.add(layout.buildDirectory.dir("rustJniLibs").get().asFile.absolutePath)
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// ---------------------------------------------------------------------------
// Rust core (JNI) build.
//
// The native crate is built with cargo directly instead of the archived
// rust-android-gradle plugin so the toolchain works with AGP 9. Each ABI's
// shared object is copied into build/rustJniLibs/<abi>/, which the main
// source set packages as a normal jniLibs directory.
// ---------------------------------------------------------------------------
fun findNdkClang(triple: String, apiLevel: Int): String {
    val candidates = linkedSetOf<File>()
    for (env in listOf("ANDROID_NDK_PATH", "ANDROID_NDK_ROOT", "ANDROID_NDK_HOME")) {
        System.getenv(env)?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
    }
    for (sdkEnv in listOf("ANDROID_SDK_ROOT", "ANDROID_HOME")) {
        System.getenv(sdkEnv)?.takeIf { it.isNotBlank() }?.let { sdk ->
            File(sdk, "ndk").listFiles()?.filter { it.isDirectory }?.let { candidates += it }
        }
    }
    val relative = "toolchains/llvm/prebuilt/linux-x86_64/bin/$triple$apiLevel-clang"
    candidates.forEach { ndk ->
        val clang = File(ndk, relative)
        if (clang.isFile) return clang.absolutePath
    }
    error("Android NDK clang not found for $triple (API $apiLevel). Looked in: ${candidates.joinToString()}")
}

rustAbiTargets.forEach { (abi, triple) ->
    val taskName = "cargoBuild" + abi.replaceFirstChar { it.uppercaseChar() }
    val abiUnderscore = abi.replace('-', '_')
    val tripleUnderscore = triple.replace('-', '_')
    val outputSo = layout.buildDirectory.file("rustJniLibs/$abi/libtys_core.so")
    val cargoManifest = rootProject.file("native/Cargo.toml")
    val cargoSrc = rootProject.file("native/src")
    val cargoTargetDir = File(rootProject.projectDir, "native/target")
    tasks.register<Exec>(taskName) {
        group = "build"
        description = "Builds the Rust core shared library for $abi"
        workingDir = rootProject.projectDir
        commandLine("cargo", "build", "--release", "--target", triple, "--manifest-path", cargoManifest.absolutePath)
        inputs.files(fileTree(cargoSrc) { include("**/*.rs") }, cargoManifest)
        outputs.file(outputSo)
        doFirst {
            val clang = findNdkClang(triple, 26)
            environment("CARGO_TARGET_${tripleUnderscore.uppercase()}_LINKER", clang)
            environment("CC_$tripleUnderscore", clang)
        }
        doLast {
            val built = File(cargoTargetDir, "$triple/release/libtys_core.so")
            check(built.isFile) { "cargo did not produce $built" }
            val out = outputSo.get().asFile
            out.parentFile.mkdirs()
            built.copyTo(out, overwrite = true)
            logger.lifecycle("Packaged Rust library for $abi (${out.length()} bytes)")
        }
    }
    tasks.named("preBuild").configure { dependsOn(taskName) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // ONNX Runtime is consumed as a native-library provider only: the Rust
    // engine (tys_core) loads libonnxruntime.so from this AAR dynamically
    // via ORT_DYLIB_PATH; no Kotlin code links the ORT Java API.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // OCR for the capture pipeline (dropped by e6a0c70, restored).
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for unit tests; the android.jar stub throws.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
