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
rootProject.name = "SwishVision"
include(":app")

// Isolated Play candidate. The legacy APK project and release workflow stay as they are.
if (providers.gradleProperty("playPreview").isPresent) {
    require(!providers.gradleProperty("play").isPresent) { "The store preview is unsigned" }
    project(":app").buildFileName = "store.gradle.kts"
}
