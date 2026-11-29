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

include(
    ":performance-guard-annotations",
    ":performance-guard-ids",
    ":performance-guard-runtime",
    ":performance-guard-ksp",
    ":performance-guard-compiler",
    ":performance-guard-report",
    ":performance-guard-runtime-android",
    ":performance-guard-cli",
    ":performance-guard-gradle-plugin",
)
