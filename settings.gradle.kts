pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central, ahead of Central itself: Central
        // rate-limits (HTTP 429) the release build's fresh downloads. Anything
        // missing from the mirror still comes from Central.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central, ahead of Central itself: Central
        // rate-limits (HTTP 429) the release build's fresh downloads. Anything
        // missing from the mirror still comes from Central.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "ConvoScribe"
include(":app")