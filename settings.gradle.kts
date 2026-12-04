pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: shared CI runners often get HTTP 429 from Central itself
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central first: shared CI runners often get HTTP 429 from Central itself
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "MemeMic"
include(":app")
