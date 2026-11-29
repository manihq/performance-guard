package io.github.manihq.performanceguard.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey

/** Options passed by the Gradle plugin as `-P plugin:io.github.manihq.performance-guard:<name>=<value>`. */
object PerformanceGuardOptions {
    const val PLUGIN_ID = "io.github.manihq.performance-guard"

    val ENABLED = CompilerConfigurationKey.create<Boolean>("performance-guard enabled")
    val MODULE = CompilerConfigurationKey.create<String>("performance-guard module name")
    val SAMPLING_RATE = CompilerConfigurationKey.create<Double>("performance-guard sampling rate")
    val TRACING = CompilerConfigurationKey.create<Boolean>("performance-guard tracing")
    val BUFFER_CAPACITY = CompilerConfigurationKey.create<Int>("performance-guard buffer capacity")
    val BUFFER_DROP_OLDEST = CompilerConfigurationKey.create<Boolean>("performance-guard buffer drop oldest")

    val cliOptions = listOf(
        CliOption("enabled", "<true|false>", "Instrument @PerformanceGuard functions", required = false),
        CliOption("module", "<name>", "Module name written into the results", required = false),
        CliOption("samplingRate", "<0.0..1.0>", "Fraction of calls to measure", required = false),
        CliOption("tracing", "<true|false>", "Emit android.os.Trace sections", required = false),
        CliOption("bufferCapacity", "<int>", "Raw event buffer size, 0 = off", required = false),
        CliOption("bufferOverflow", "<DROP_NEWEST|DROP_OLDEST>", "What to drop when the buffer is full", required = false),
    )
}

class PerformanceGuardCommandLineProcessor : CommandLineProcessor {
    override val pluginId: String = PerformanceGuardOptions.PLUGIN_ID
    override val pluginOptions: Collection<AbstractCliOption> = PerformanceGuardOptions.cliOptions

    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        when (option.optionName) {
            "enabled" -> configuration.put(PerformanceGuardOptions.ENABLED, value.toBoolean())
            "module" -> configuration.put(PerformanceGuardOptions.MODULE, value)
            "samplingRate" -> configuration.put(
                PerformanceGuardOptions.SAMPLING_RATE,
                value.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: error("Invalid samplingRate '$value'"),
            )
            "tracing" -> configuration.put(PerformanceGuardOptions.TRACING, value.toBoolean())
            "bufferCapacity" -> configuration.put(
                PerformanceGuardOptions.BUFFER_CAPACITY,
                value.toIntOrNull()?.coerceAtLeast(0) ?: error("Invalid bufferCapacity '$value'"),
            )
            "bufferOverflow" -> configuration.put(PerformanceGuardOptions.BUFFER_DROP_OLDEST, value.equals("DROP_OLDEST", ignoreCase = true))
            else -> error("Unknown option ${option.optionName}")
        }
    }
}

class PerformanceGuardCompilerPluginRegistrar : CompilerPluginRegistrar() {
    override val supportsK2: Boolean = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        // Disabled means the plugin does nothing at all: the bytecode is identical to a build without it.
        if (!configuration.get(PerformanceGuardOptions.ENABLED, true)) return

        val settings = InstrumentationSettings(
            module = configuration.get(PerformanceGuardOptions.MODULE, ""),
            samplingRate = configuration.get(PerformanceGuardOptions.SAMPLING_RATE, 1.0),
            tracing = configuration.get(PerformanceGuardOptions.TRACING, false),
            bufferCapacity = configuration.get(PerformanceGuardOptions.BUFFER_CAPACITY, 0),
            bufferDropOldest = configuration.get(PerformanceGuardOptions.BUFFER_DROP_OLDEST, false),
        )
        val messages = configuration.get(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.NONE)
        IrGenerationExtension.registerExtension(PerformanceGuardIrExtension(settings, messages))
    }
}

data class InstrumentationSettings(
    val module: String,
    val samplingRate: Double,
    val tracing: Boolean,
    val bufferCapacity: Int,
    val bufferDropOldest: Boolean,
)
