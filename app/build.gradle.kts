plugins {
    id("com.android.application") version "8.9.1"
    id("org.jetbrains.kotlin.android") version "1.9.23"
}
android {
    namespace = "com.creatiq.penprobe"
    compileSdk = 36
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.creatiq.gallery"
        minSdk = 26
        targetSdk = 36
        versionCode = 197
        versionName = "0.100.5"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        getByName("debug") { buildConfigField("boolean", "NATIVE_ENGINE", "false") }
        getByName("release") { buildConfigField("boolean", "NATIVE_ENGINE", "false") }
        // Creatiq GL: the new engines, installed next to the stable app (its own package and projects).
        create("gl") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".gl"
            versionNameSuffix = "-gl"
            matchingFallbacks += listOf("debug")
            buildConfigField("boolean", "NATIVE_ENGINE", "true")
        }
    }
    // Test builds from GitHub are all signed with this one key, so a new build installs over the
    // previous one (keeping projects). It is only for test builds: never use it for Google Play.
    signingConfigs {
        getByName("debug") {
            storeFile = file("creatiq-test.keystore")
            storePassword = "creatiq-test"
            keyAlias = "creatiq-test"
            keyPassword = "creatiq-test"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
}
