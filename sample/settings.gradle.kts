// The sample consumes Performance Guard exactly like an app would, except that the plugin and
// libraries come from the parent build instead of a Maven repository.
pluginManagement {
    includeBuild("..")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

includeBuild("..")

rootProject.name = "performance-guard-sample"

include(":core", ":feature-invoice", ":feature-customer", ":feature-dashboard", ":app")
