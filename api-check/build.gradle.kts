// Not published. Compiles pdf-core's sources as an Android library against
// android.jar with minSdk 24, so `lint` reports any API newer than that
// (java.time, java.nio.file, java.util.Base64...). Run: gradlew :api-check:lint
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.ziracode.pdflib.apicheck"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
    }

    sourceSets["main"].kotlin.srcDir("../pdf-core/src/main/kotlin")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        error += "NewApi"
        // Only the API level matters here; style checks belong to the real modules.
        checkOnly += setOf("NewApi", "InlinedApi", "ObsoleteSdkInt")
    }
}
