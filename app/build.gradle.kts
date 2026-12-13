plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "1.9.23"
}
android {
    namespace = "com.creatiq.penprobe"
    compileSdk = 35
    buildToolsVersion = "34.0.0"
    defaultConfig {
        applicationId = "com.creatiq.gallery"
        minSdk = 26
        targetSdk = 34
        versionCode = 148
        versionName = "0.76.2"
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
