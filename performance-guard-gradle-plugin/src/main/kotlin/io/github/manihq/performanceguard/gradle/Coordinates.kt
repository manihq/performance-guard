package io.github.manihq.performanceguard.gradle

import java.util.Properties

/** Maven coordinates of the Performance Guard artifacts this plugin version belongs to. */
internal object Coordinates {
    private val properties = Properties().apply {
        Coordinates::class.java.getResourceAsStream("coordinates.properties")?.use(::load)
            ?: error("Performance Guard plugin jar is missing coordinates.properties")
    }

    val group: String = properties.getProperty("group")
    val version: String = properties.getProperty("version")

    fun artifact(name: String) = "$group:$name:$version"

    val annotations get() = artifact("performance-guard-annotations")
    val runtime get() = artifact("performance-guard-runtime")
    val runtimeAndroid get() = artifact("performance-guard-runtime-android")
    val processor get() = artifact("performance-guard-ksp")
    const val COMPILER = "performance-guard-compiler"
}
