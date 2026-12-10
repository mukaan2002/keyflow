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
rootProject.name = "Keyflow"
include(":core")
// The Android app needs the Android SDK; skip it when building only the core (e.g. CI without the SDK).
if (System.getenv("KEYFLOW_CORE_ONLY") == null) include(":app")
