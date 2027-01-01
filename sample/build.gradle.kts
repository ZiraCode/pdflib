plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.ziracode.pdflib.sample"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.ziracode.pdflib.sample"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = project.version.toString()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

val samplePdf = tasks.register<Sync>("copySamplePdf") {
    from(rootProject.file("corpus/libreoffice-links.pdf"))
    into(layout.buildDirectory.dir("generated/samplePdf"))
}

android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/samplePdf"))
tasks.named("preBuild") { dependsOn(samplePdf) }

dependencies {
    implementation(project(":pdf-view"))
}
