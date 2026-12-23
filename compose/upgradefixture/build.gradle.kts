plugins {
    id("com.android.application")
}
android {
    namespace = "com.vysp3r.anthology.upgradefixture"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig { applicationId = "com.vysp3r.anthology.test"; minSdk = 24; targetSdk = 37 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    sourceSets.getByName("main").kotlin.directories.add(file("../app/src/androidTest/java/com/vysp3r/anthology/upgrade").absolutePath)
}
dependencies {
    implementation("androidx.test:runner:1.7.0")
    implementation("junit:junit:4.13.2")
}
