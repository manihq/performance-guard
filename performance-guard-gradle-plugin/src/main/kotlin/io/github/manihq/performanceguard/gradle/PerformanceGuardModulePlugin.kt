package io.github.manihq.performanceguard.gradle

import com.google.devtools.ksp.gradle.KspExtension
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilerPluginSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.SubpluginArtifact
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption

/**
 * Applied by [PerformanceGuardPlugin] to every Kotlin module. Not applied by users directly.
 *
 * When Performance Guard is enabled:
 * - the KSP processor writes the module's manifest;
 * - the compiler plugin instruments the configured variants (Android) or `main`/`test` (JVM);
 * - the runtime is added to exactly those variants;
 * - test tasks write raw results to `build/performance-guard/raw/<task>/`.
 * When disabled, only the annotation is added (compile-only), so nothing changes in the output.
 */
class PerformanceGuardModulePlugin : KotlinCompilerPluginSupportPlugin {

    private lateinit var extension: PerformanceGuardExtension

    override fun apply(target: Project) {
        extension = PerformanceGuardPlugin.extensionOf(target)
        val android = isAndroid(target)
        target.dependencies.add("compileOnly", Coordinates.annotations)
        if (android) {
            // Unit tests of instrumented variants run the instrumented classes, so they need the annotation too.
            target.configurations.matching { it.name == "testCompileOnly" }.configureEach {
                it.dependencies.add(target.dependencies.create(Coordinates.annotations))
            }
        }
        if (!extension.enabled.get()) return

        val variants = extension.variants.get()
        checkReleaseVariants(variants)

        if (android) {
            variants.forEach { variant ->
                target.configurations.matching { it.name == "${variant}Implementation" }.configureEach { configuration ->
                    configuration.dependencies.add(target.dependencies.create(Coordinates.runtime))
                    configuration.dependencies.add(target.dependencies.create(Coordinates.runtimeAndroid))
                }
            }
        } else {
            target.dependencies.add("implementation", Coordinates.runtime)
        }

        target.pluginManager.apply("com.google.devtools.ksp")
        target.dependencies.add("ksp", Coordinates.processor)
        target.extensions.configure(KspExtension::class.java) { it.arg("performanceGuard.module", target.path) }

        target.tasks.withType(Test::class.java).configureEach { test ->
            if (!android || variants.any { test.name.contains(it, ignoreCase = true) }) {
                PerformanceGuardPlugin.configureTestTask(test)
            }
        }
        RootTasks.contribute(target, variants, android)
    }

    override fun getCompilerPluginId(): String = "io.github.manihq.performance-guard"

    override fun getPluginArtifact(): SubpluginArtifact =
        SubpluginArtifact(Coordinates.group, Coordinates.COMPILER, Coordinates.version)

    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>): Boolean {
        if (!extension.enabled.get()) return false
        return when (kotlinCompilation.platformType) {
            KotlinPlatformType.androidJvm -> baseVariant(kotlinCompilation.name) in extension.variants.get()
            KotlinPlatformType.jvm -> true
            else -> false
        }
    }

    override fun applyToCompilation(kotlinCompilation: KotlinCompilation<*>): Provider<List<SubpluginOption>> {
        val project = kotlinCompilation.target.project
        return project.provider {
            listOf(
                SubpluginOption("enabled", "true"),
                SubpluginOption("module", project.path),
                SubpluginOption("samplingRate", extension.samplingRate.get().toString()),
                SubpluginOption("tracing", extension.tracing.get().toString()),
                SubpluginOption("bufferCapacity", extension.bufferCapacity.get().toString()),
                SubpluginOption("bufferOverflow", extension.bufferOverflow.get()),
            )
        }
    }

    private fun checkReleaseVariants(variants: Set<String>) {
        val release = variants.filter { it.contains("release", ignoreCase = true) }
        if (release.isNotEmpty() && !extension.allowReleaseInstrumentation.get()) {
            throw GradleException(
                "Performance Guard would instrument release variant(s) $release. Measuring code that ships to users " +
                    "is almost never intended; set performanceGuard.allowReleaseInstrumentation = true if it is.",
            )
        }
    }

    internal companion object {
        fun isAndroid(project: Project) =
            project.pluginManager.hasPlugin("com.android.application") ||
                project.pluginManager.hasPlugin("com.android.library") ||
                project.pluginManager.hasPlugin("org.jetbrains.kotlin.android")

        /** `debugUnitTest` → `debug`, `benchmarkAndroidTest` → `benchmark`. */
        fun baseVariant(compilationName: String): String =
            compilationName.removeSuffix("UnitTest").removeSuffix("AndroidTest")
    }
}
