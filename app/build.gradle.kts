plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
}

val full = providers.gradleProperty("full").isPresent
android {
    namespace = "com.personalassistant"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.personalassistant"
        minSdk = 30
        targetSdk = 36
        versionCode = if (full) 2 else 1
        versionName = if (full) "0.1-full" else "0.1-local"
        if (full) {
            ndk { abiFilters += "arm64-v8a" }
            externalNativeBuild.cmake.arguments += listOf("-DANDROID_STL=c++_static", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
        }
    }
    sourceSets["main"].java.srcDir(if (full) "src/full/java" else "src/local/java")
    if (full) {
        sourceSets["main"].assets.srcDir("../vendor/assets")
        externalNativeBuild.cmake.path = file("src/main/cpp/CMakeLists.txt")
    }
    val localKey = rootProject.file("build/debug.keystore")
    if (localKey.exists()) signingConfigs.getByName("debug").storeFile = localKey
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    if (full) implementation(files("../vendor/sherpa-onnx-1.12.23.aar"))
}
