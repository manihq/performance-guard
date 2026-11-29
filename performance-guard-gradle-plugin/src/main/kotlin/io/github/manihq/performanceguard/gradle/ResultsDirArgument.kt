package io.github.manihq.performanceguard.gradle

import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Internal
import org.gradle.process.CommandLineArgumentProvider

/** Passes the results directory to test JVMs without making it a cache-relevant input. */
internal class ResultsDirArgument(@get:Internal val path: Provider<String>) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf("-D${PerformanceGuardPlugin.OUTPUT_DIR_PROPERTY}=${path.get()}")
}
