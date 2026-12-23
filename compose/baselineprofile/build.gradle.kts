plugins {
    id("com.android.test")
    id("androidx.baselineprofile")
}
android {
    namespace = "com.vysp3r.anthology.benchmark"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    targetProjectPath = ":app"
    defaultConfig {
        minSdk = 30
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
baselineProfile { useConnectedDevices = true }
dependencies {
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test:runner:1.7.0")
    implementation("androidx.test.uiautomator:uiautomator:2.4.1")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
}
