import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.plugins.signing.SigningExtension

// Plugin versions shared by all modules.
plugins {
    id("com.android.application") version "8.11.2" apply false
    id("com.android.library") version "8.11.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.20" apply false
}

allprojects {
    group = "io.github.ziracode"
    version = "0.1.0"
}

// ------------------------------------------------------------------ publishing
//
// Modules that apply `maven-publish` publish to a local
// staging folder; `centralBundle` zips it for the Maven Central Portal, where
// it is uploaded by hand. Select a local GPG key with signing.gnupg.keyName,
// or supply signingInMemoryKey and signingInMemoryKeyPassword outside the repo.

val stagingDir = layout.buildDirectory.dir("staging-deploy")
val signingKey = providers.gradleProperty("signingInMemoryKey").orNull?.takeIf { it.isNotBlank() }
val gpgKey = providers.gradleProperty("signing.gnupg.keyName").orNull?.takeIf { it.isNotBlank() }
val modules = listOf("pdf-core", "pdf-android", "pdf-view")

subprojects {
    plugins.withId("maven-publish") {
        // Ship the same bilingual guides for all Kotlin modules. API KDoc is in the sources JAR.
        val guides = tasks.register<Jar>("guidesJar") {
            archiveClassifier.set("javadoc")
            from(rootProject.file("README.md"), rootProject.file("README.es.md"))
            from(rootProject.file("docs/logo.svg")) { into("docs") }
        }
        extensions.configure<PublishingExtension> {
            repositories {
                maven {
                    name = "staging"
                    url = uri(stagingDir)
                }
            }
            publications.withType<MavenPublication>().configureEach {
                artifact(guides)
                pom {
                    name.set(project.name)
                    description.set(provider { project.description ?: project.name })
                    url.set("https://github.com/ZiraCode/pdflib")
                    licenses {
                        license {
                            name.set("Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                            distribution.set("repo")
                        }
                    }
                    developers {
                        developer {
                            id.set("ZiraCode")
                            name.set("ZiraCode")
                            url.set("https://github.com/ZiraCode")
                        }
                    }
                    scm {
                        url.set("https://github.com/ZiraCode/pdflib")
                        connection.set("scm:git:https://github.com/ZiraCode/pdflib.git")
                        developerConnection.set("scm:git:ssh://git@github.com/ZiraCode/pdflib.git")
                    }
                }
            }
        }
    }
    plugins.withId("signing") {
        if (gpgKey != null || signingKey != null) {
            val publications = extensions.getByType<PublishingExtension>().publications
            extensions.configure<SigningExtension> {
                if (gpgKey != null) {
                    useGpgCmd()
                } else {
                    useInMemoryPgpKeys(signingKey, providers.gradleProperty("signingInMemoryKeyPassword").orNull)
                }
                sign(publications)
            }
        }
    }
}

val checkRelease = tasks.register("checkRelease") {
    doLast {
        check(!project.version.toString().endsWith("SNAPSHOT")) { "Central requires a release version." }
        check(gpgKey != null || signingKey != null) {
            "Set signing.gnupg.keyName or signingInMemoryKey outside the repository."
        }
    }
}

val cleanStaging = tasks.register<Delete>("cleanStaging") {
    description = "Deletes the local staging repository."
    delete(stagingDir)
}

tasks.register<Zip>("centralBundle") {
    group = "publishing"
    description = "Publishes the libraries to build/staging-deploy and zips them for the Maven Central Portal."
    dependsOn(checkRelease, cleanStaging)
    dependsOn(modules.map { ":${it}:publishAllPublicationsToStagingRepository" })
    from(stagingDir) { exclude("**/maven-metadata*") }
    archiveFileName.set("central-bundle.zip")
    destinationDirectory.set(layout.buildDirectory.dir("central"))
    doFirst {
        val release = project.version.toString()
        for (module in modules) {
            val dir = stagingDir.get().asFile.resolve("io/github/ziracode/$module/$release")
            val binary = if (module == "pdf-core") ".jar" else ".aar"
            for (suffix in listOf(binary, "-sources.jar", "-javadoc.jar", ".module", ".pom")) {
                val artifact = "$module-$release$suffix"
                for (extra in listOf("", ".asc", ".md5", ".sha1")) {
                    check(dir.resolve(artifact + extra).length() > 0) { "Missing $artifact$extra" }
                }
            }
        }
    }
}

// Fail before clearing prior output when the release configuration is incomplete.
cleanStaging.configure { mustRunAfter(checkRelease) }
subprojects {
    tasks.matching { it.name.endsWith("ToStagingRepository") }.configureEach { mustRunAfter(cleanStaging) }
}
