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
        // Google Home APIs SDK (not on Google Maven): downloaded from developers.home.google.com, hosted here.
        maven { url = uri("libs/m2") }
        // Meta's Wearables SDK (mwdat-core, mwdat-camera) comes from Maven Central: no token needed.
    }
}

rootProject.name = "Ronie"
include(":app")
