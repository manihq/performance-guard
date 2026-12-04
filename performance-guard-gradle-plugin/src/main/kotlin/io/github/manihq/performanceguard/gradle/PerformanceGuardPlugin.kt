package io.github.manihq.performanceguard.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test

/**
 * Apply once, in the root project:
 *
 * ```kotlin
 * plugins { id("io.github.manihq.performance-guard") version "<version>" }
 * ```
 *
 * Every Kotlin JVM module and every Android module (AGP 8 with the Kotlin Android plugin, or
 * AGP 9 with built-in Kotlin) is then set up
 * automatically (KSP processor, compiler plugin, runtime, test output), and the root
 * project gets `performanceGuardReport`, `performanceGuardCheck` and
 * `performanceGuardUpdateBaseline`.
 */
class PerformanceGuardPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        if (project != project.rootProject) {
            throw GradleException(
                "Apply io.github.manihq.performance-guard in the root project only (found in ${project.path}). " +
                    "It configures every Kotlin module from there.",
            )
        }
        val extension = project.extensions.create("performanceGuard", PerformanceGuardExtension::class.java)
        extension.setDefaults(project)
        RootTasks.register(project, extension)

        project.allprojects { module ->
            // AGP 9 compiles Kotlin itself ("built-in Kotlin") and no longer applies
            // org.jetbrains.kotlin.android, so Android modules are recognised by the AGP plugin IDs.
            // Applying the module plugin twice is a no-op, so a module matching several IDs is fine.
            KOTLIN_MODULE_PLUGINS.forEach { id ->
                module.pluginManager.withPlugin(id) {
                    module.pluginManager.apply(PerformanceGuardModulePlugin::class.java)
                }
            }
        }
    }

    private fun PerformanceGuardExtension.setDefaults(project: Project) {
        enabled.convention(
            project.providers.gradleProperty("performanceGuard").map { it.toBoolean() }.orElse(false),
        )
        variants.convention(setOf("debug"))
        allowReleaseInstrumentation.convention(false)
        samplingRate.convention(1.0)
        tracing.convention(false)
        bufferCapacity.convention(0)
        bufferOverflow.convention("DROP_NEWEST")
        baselineFile.convention(project.layout.projectDirectory.file("performance-baseline.json"))
        thresholds.convention(mapOf("p50" to 0.10, "p95" to 0.15))
        warnAt.convention(0.5)
        minimumSamples.convention(30)
        noiseFloorMillis.convention(1.0)
        failOnRegression.convention(true)
        adbExecutable.convention("adb")
    }

    internal companion object {
        const val RAW_DIR = "performance-guard/raw"
        val KOTLIN_MODULE_PLUGINS = listOf(
            "org.jetbrains.kotlin.jvm",
            "org.jetbrains.kotlin.android",
            "com.android.application",
            "com.android.library",
        )
        const val OUTPUT_DIR_PROPERTY = "performanceguard.outputDir"

        fun extensionOf(project: Project): PerformanceGuardExtension =
            project.rootProject.extensions.getByType(PerformanceGuardExtension::class.java)

        fun configureTestTask(test: Test) {
            val dir = test.project.layout.buildDirectory.dir("$RAW_DIR/${test.name}")
            test.outputs.dir(dir).withPropertyName("performanceGuardResults")
            test.jvmArgumentProviders.add(ResultsDirArgument(dir.map { it.asFile.absolutePath }))
            // Results from an earlier run must not leak into this one.
            test.doFirst { dir.get().asFile.deleteRecursively() }
        }
    }
}
