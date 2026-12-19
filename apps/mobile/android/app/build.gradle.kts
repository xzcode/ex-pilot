import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val revision = providers.environmentVariable("EX_PILOT_BUILD_REVISION").orElse("development").get()
require(revision == "development" || revision.matches(Regex("[0-9a-f]{40}")))

android {
    namespace = "com.exzone.pilot.mobile"
    compileSdk = 36
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.exzone.pilot.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-preview.1"
        buildConfigField("String", "BUILD_REVISION", "\"$revision\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = true; checkReleaseBuilds = true }
    buildTypes {
        release { isMinifyEnabled = false }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies { testImplementation("junit:junit:4.13.2") }
