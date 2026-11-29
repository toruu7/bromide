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

rootProject.name = "OpenFilm"
include(":app")
include(":core-capture-contract")
include(":core-filmpack")
include(":core-camera")
include(":core-film-engine")
include(":core-session")
