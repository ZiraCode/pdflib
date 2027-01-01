plugins {
    id("org.jetbrains.kotlin.jvm")
    `maven-publish`
    signing
}

description = "Pure Kotlin PDF reading core: links, outline, text, search and decryption. No dependencies."

// Pure JVM module: no android.* and no dependencies beyond the Kotlin stdlib.
// Remember the API 24 rule: no java.time, java.nio.file or java.util.Base64.
kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}

tasks.test {
    systemProperty("pdflib.project.version", project.version.toString())
}

publishing {
    publications {
        create<MavenPublication>("release") {
            from(components["java"])
            artifactId = "pdf-core"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
