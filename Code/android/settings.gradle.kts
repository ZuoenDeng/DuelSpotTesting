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

rootProject.name = "DuelSpotStepper"
include(":app")
include(":core-modbus")
include(":core-process")
include(":driver-cl257r")
include(":driver-resistance")
include(":driver-y201")
include(":transport-serial")
