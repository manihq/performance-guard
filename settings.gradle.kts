pluginManagement {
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
        gradlePluginPortal()
    }
}

rootProject.name = "performance-guard"

// runtime-android, cli and gradle-plugin are added as they land.
include(
    ":performance-guard-annotations",
    ":performance-guard-ids",
    ":performance-guard-runtime",
    ":performance-guard-ksp",
    ":performance-guard-compiler",
    ":performance-guard-report",
)
