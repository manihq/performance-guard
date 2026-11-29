package io.github.manihq.performanceguard.compiler

import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files

/**
 * Compiles Kotlin sources in-process with the real Kotlin compiler, optionally with the
 * Performance Guard plugin, and loads the result. Used to prove instrumentation keeps
 * program behaviour identical.
 */
object TestCompiler {

    enum class Plugin { NONE, DISABLED, ENABLED }

    class Result(val exitCode: ExitCode, val messages: String, val outputDir: File) {
        val ok get() = exitCode == ExitCode.OK

        fun loader(): ClassLoader = URLClassLoader(arrayOf(outputDir.toURI().toURL()), TestCompiler::class.java.classLoader)

        /** Calls `object <name> { fun run(): Any? }` and returns its result. */
        fun run(objectName: String = "Scenario"): Any? {
            val cls = loader().loadClass(objectName)
            val instance = cls.getField("INSTANCE").get(null)
            return cls.getMethod("run").invoke(instance)
        }

        /** All .class files, path → bytes, for bytecode comparisons. */
        fun classes(): Map<String, ByteArray> = outputDir.walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .associate { it.relativeTo(outputDir).path to it.readBytes() }
    }

    fun compile(source: String, plugin: Plugin = Plugin.ENABLED, vararg options: String): Result {
        val work = Files.createTempDirectory("pg-compile").toFile()
        val src = File(work, "Source.kt").apply { writeText(source) }
        val out = File(work, "out").apply { mkdirs() }

        val args = mutableListOf(
            "-no-stdlib", "-no-reflect",
            "-jvm-target", "11",
            "-classpath", classpath(),
            "-d", out.absolutePath,
        )
        if (plugin != Plugin.NONE) {
            args += "-Xplugin=${pluginClasspath()}"
            args += listOf("-P", "plugin:${PerformanceGuardOptions.PLUGIN_ID}:enabled=${plugin == Plugin.ENABLED}")
            args += listOf("-P", "plugin:${PerformanceGuardOptions.PLUGIN_ID}:module=:test")
            options.forEach { args += listOf("-P", "plugin:${PerformanceGuardOptions.PLUGIN_ID}:$it") }
        }
        args += src.absolutePath

        val buffer = ByteArrayOutputStream()
        val exit = K2JVMCompiler().exec(PrintStream(buffer), *args.toTypedArray())
        return Result(exit, buffer.toString(), out)
    }

    private fun jarOf(className: String): String =
        File(Class.forName(className).protectionDomain.codeSource.location.toURI()).absolutePath

    private fun classpath(): String = listOf(
        jarOf("kotlin.Unit"),
        jarOf("io.github.manihq.performanceguard.PerformanceGuard"),
        jarOf("io.github.manihq.performanceguard.runtime.PerformanceGuardRuntime"),
        jarOf("kotlinx.coroutines.CoroutineScope"),
    ).distinct().joinToString(File.pathSeparator)

    /** The plugin must be loaded from a jar with its META-INF/services entries (built by Gradle). */
    private fun pluginClasspath(): String = listOfNotNull(
        System.getProperty("pg.pluginJar") ?: error("Run through Gradle: -Dpg.pluginJar is not set"),
        System.getProperty("pg.idsJar"),
    ).joinToString(",")
}
