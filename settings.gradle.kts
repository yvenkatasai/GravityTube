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
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "AntigravityMediaAcquisition"

// Modules
include(":app")
include(":domain")
include(":core:common")
include(":core:database")
include(":core:network")
include(":core:security")
include(":core:media")
include(":engine:resolver")
include(":engine:download")
include(":engine:processor")
include(":engine:verifier")
include(":feature:acquisition")
include(":feature:library")
include(":feature:settings")
include(":feature:intelligence")
