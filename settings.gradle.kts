pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "notes-android"
include(":sync-core")
include(":drive")
include(":updates")
include(":app")

// A home screen for the tests on an emulator. Not a part of the app.
include(":test-launcher")
project(":test-launcher").projectDir = file("ci/launcher")
