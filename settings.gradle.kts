pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "pdflib"
include(":pdf-core")
include(":pdf-android")
include(":pdf-view")
include(":sample")
// Not published: compiles pdf-core's sources as Android code so lint checks minSdk 24.
include(":api-check")
