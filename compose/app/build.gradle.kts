import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("androidx.baselineprofile")
}
android {
    namespace = "com.vysp3r.anthology"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "com.vysp3r.anthology"
        minSdk = 30
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        targetSdk = 37
        versionCode = 10
        versionName = "0.7.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true; resValues = true }
    compileOptions { isCoreLibraryDesugaringEnabled = true; sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
            resValue("string", "app_name", "Anthology Dev")
        }
        release {
            resValue("string", "app_name", "Anthology")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    sourceSets.getByName("main").apply {
        res.directories.add(file("../../android/res").absolutePath)
        kotlin.directories.add(layout.buildDirectory.dir("generated/platformSources").get().asFile.absolutePath)
    }
    sourceSets.getByName("test").kotlin.directories.add(file("../../android/unit").absolutePath)
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
baselineProfile { automaticGenerationDuringBuild = false }
dependencies {
    baselineProfile(project(":baselineprofile"))
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.4")
    // SQLite 3.50.4 is available from the upstream commit; Requery did not publish a tag.
    implementation("com.github.requery:sqlite-android:0bbaa7a8b4")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1") {
        // NewPipe uses Rhino's interpreter directly; Android has no JSR223 runtime.
        exclude(group = "org.mozilla", module = "rhino-engine")
    }
    // Expose the extractor's already pinned runtime parser to its public channel APIs.
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Materialize only approved tracked platform sources in package-shaped directories.
// Dashboard bridge implementations have been retired from the tracked sources.
val stagePlatformSources = tasks.register<Sync>("stagePlatformSources") {
    from("../../android/src") {
        into("com/vysp3r/anthology")
    }
    into(layout.buildDirectory.dir("generated/platformSources"))
}
tasks.named("preBuild").configure { dependsOn(stagePlatformSources) }
tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") }.configureEach { dependsOn(stagePlatformSources) }
tasks.matching { it.name.contains("Lint") || it.name.startsWith("lint") }.configureEach { dependsOn(stagePlatformSources) }

// Reuse existing platform regression sources without including dashboard-bridge tests.
val stagePlatformTests = tasks.register<Sync>("stagePlatformTests") {
    from("../../android/tests") {
        include("NativeStorageTest.kt", "OfflineUnlockTest.kt", "NativeDialogsTest.kt",
            "MusicArtworkTest.kt", "MusicRangeSourceTest.kt", "MusicStartupRangeTest.kt", "MusicCacheTest.kt", "NativeConnectionRecoveryTest.kt",
            "BluetoothMusicTest.kt", "CarMusicResumeTest.kt")
    }
    into(layout.buildDirectory.dir("generated/platformTests"))
}
android.sourceSets.getByName("androidTest").kotlin.directories.add(layout.buildDirectory.dir("generated/platformTests").get().asFile.absolutePath)
tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") }.configureEach {
    if (name.contains("AndroidTest")) dependsOn(stagePlatformTests)
}

// Build the pinned reference Argon2 directly; no Node, Rust, Tauri or generated Android project.
val argonSource = file("../../android/argon2")
val argonOutput = layout.buildDirectory.dir("generated/argon2")
val localSdkProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val argonBuilds = listOf("arm64-v8a" to "aarch64-linux-android24", "armeabi-v7a" to "armv7a-linux-androideabi24", "x86_64" to "x86_64-linux-android24").map { (abi, target) ->
    tasks.register<Exec>("buildArgon2" + abi.replace("-", "").replace("_", "")) {
        inputs.dir(argonSource)
        val output = argonOutput.map { it.file("$abi/libglasshaven_argon2.so") }
        outputs.file(output)
        doFirst {
            output.get().asFile.parentFile.mkdirs()
            val sdk = localSdkProperties.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: "/opt/android-sdk"
            val ndk = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("NDK_HOME") ?: "$sdk/ndk/30.0.16248370"
            require(file("$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/$target-clang").isFile) {
                "Install NDK 30.0.16248370 in Android Studio's SDK Manager (Show Package Details). This native build currently requires x86_64 Linux."
            }
            commandLine(listOf("$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/$target-clang", "-shared", "-fPIC", "-O3", "-pthread", "-Wl,-z,max-page-size=16384", "-Wl,-z,relro,-z,now", "-I${argonSource}/vendor/include", "-I${argonSource}/vendor/src", "${argonSource}/bridge.c") +
                listOf("argon2.c", "core.c", "encoding.c", "ref.c", "thread.c", "blake2/blake2b.c").map { "${argonSource}/vendor/src/$it" } + listOf("-o", output.get().asFile.absolutePath))
        }
    }
}
android.sourceSets.getByName("main").jniLibs.directories.add(argonOutput.get().asFile.absolutePath)
tasks.named("preBuild").configure { dependsOn(argonBuilds) }
// Lint also reads generated instrumentation sources independently of compilation.
tasks.matching { it.name.contains("AndroidTest") }.configureEach { dependsOn(stagePlatformTests) }

// Android vendors the versioned desktop schema; reject edited or stale generated assets.
val verifySharedSchema = tasks.register<Exec>("verifySharedSchema") {
    workingDir(rootProject.projectDir)
    commandLine("python3", "scripts/sync-shared-schema.py", "--check")
}
tasks.named("preBuild").configure { dependsOn(verifySharedSchema) }
