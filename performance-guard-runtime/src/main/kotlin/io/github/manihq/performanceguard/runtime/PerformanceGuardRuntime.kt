package io.github.manihq.performanceguard.runtime

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.LongAdder

/**
 * Entry point used by instrumented code and by test/benchmark harnesses.
 *
 * Instrumented code only calls [site] (once per function, from a static initialiser)
 * and [classify]. Everything else is for harnesses:
 * - [flush] writes the current results to [outputDirectory];
 * - [reset] clears all counters (e.g. between benchmark iterations).
 *
 * Configuration (all optional):
 * - JVM system property `performanceguard.outputDir`: where [flush] writes, and enables a
 *   flush on JVM shutdown. The Gradle plugin sets this for unit-test tasks.
 * - `performanceguard.enabled=false` turns measurement off at run time.
 * On Android, `performance-guard-runtime-android` configures everything automatically.
 *
 * The runtime never throws into application code: failures are counted in
 * `internalErrors` and reported.
 */
public object PerformanceGuardRuntime {

    internal class Registry {
        val sites = ConcurrentHashMap<String, Site>()

        @Volatile
        var enabled: Boolean = System.getProperty("performanceguard.enabled")?.toBooleanStrictOrNull() ?: true

        @Volatile
        var tracer: Tracer = Tracer.NONE

        @Volatile
        var buffer: EventBuffer? = null

        val internalErrors = LongAdder()
    }

    internal val registry = Registry()

    private val environment = ConcurrentHashMap<String, String>()
    private val flushCount = AtomicInteger()
    private val shutdownHookInstalled = AtomicBoolean()

    @Volatile
    private var outputDir: File? = System.getProperty("performanceguard.outputDir")?.let(::File)

    init {
        environment["runtime"] = "jvm"
        environment["vm"] = "${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}"
        System.getProperty("os.arch")?.let { environment["arch"] = it }
        if (outputDir != null) installShutdownFlush()
    }

    /**
     * Called by instrumented code once per guarded function. Returns the existing site if
     * the same ID was already registered (e.g. a class loaded by two class loaders).
     */
    @JvmStatic
    public fun site(id: String, module: String, flags: Int, samplingRate: Double, bufferCapacity: Int): Site {
        if (bufferCapacity > 0 && registry.buffer == null) {
            synchronized(registry) {
                if (registry.buffer == null) {
                    val overflow = if (flags and Site.Flags.BUFFER_DROP_OLDEST != 0) {
                        EventBuffer.Overflow.DROP_OLDEST
                    } else {
                        EventBuffer.Overflow.DROP_NEWEST
                    }
                    registry.buffer = EventBuffer(bufferCapacity, overflow)
                }
            }
        }
        return registry.sites.getOrPut(id) { Site(id, module, flags, samplingRate, registry) }
    }

    /** Maps an exception thrown by a guarded function to an [Outcome]. */
    @JvmStatic
    public fun classify(error: Throwable): Int =
        // kotlinx.coroutines.CancellationException is a typealias of this class on the JVM.
        if (error is CancellationException) Outcome.CANCELLED else Outcome.FAILURE

    /** Turns measurement on or off at run time. Instrumented code still runs normally. */
    @JvmStatic
    public var enabled: Boolean
        get() = registry.enabled
        set(value) {
            registry.enabled = value
        }

    /** Where [flush] writes result files. Setting it also enables a flush on JVM shutdown. */
    @JvmStatic
    public var outputDirectory: File?
        get() = outputDir
        set(value) {
            outputDir = value
            if (value != null) installShutdownFlush()
        }

    /** Adds details about the device/JVM to every result file (used to compare like with like). */
    @JvmStatic
    public fun putEnvironment(key: String, value: String) {
        environment[key] = value
    }

    /** Installs a tracer (Android uses `android.os.Trace`). */
    @JvmStatic
    public fun setTracer(tracer: Tracer) {
        registry.tracer = tracer
    }

    /**
     * Writes all results collected so far to a new file in [outputDirectory] and returns it,
     * or `null` if there is nothing to write, no directory is set, or writing failed.
     * Safe to call from any thread; never throws.
     */
    @JvmStatic
    public fun flush(): File? {
        val dir = outputDir ?: return null
        return try {
            val sites = registry.sites.values.toList()
            if (sites.isEmpty()) return null
            dir.mkdirs()
            val name = "raw-results-${processTag()}-${flushCount.incrementAndGet()}.json"
            val target = File(dir, name)
            val temp = File(dir, "$name.tmp")
            temp.writeText(ResultsWriter.write(sites, environment.toMap(), registry))
            if (!temp.renameTo(target)) {
                temp.delete()
                registry.internalErrors.increment()
                return null
            }
            target
        } catch (t: Throwable) {
            registry.internalErrors.increment()
            null
        }
    }

    /** Clears all collected measurements; registered sites stay registered. */
    @JvmStatic
    public fun reset() {
        // Instrumented code holds its Site in a static field, so counters are cleared in place.
        registry.sites.values.forEach { it.reset() }
        registry.buffer?.drain()
    }

    /** Current counters of every registered function, sorted by ID. For tests and harnesses. */
    @JvmStatic
    public fun snapshot(): List<SiteSnapshot> = registry.sites.values.sortedBy { it.id }.map { site ->
        val min = site.min.get()
        val max = site.max.get()
        SiteSnapshot(
            id = site.id,
            module = site.module,
            isSuspend = site.isSuspend,
            invocations = site.invocations.sum(),
            sampled = site.sampled.sum(),
            failures = site.failures.sum(),
            cancelled = site.cancelled.sum(),
            minNanos = if (min == Long.MAX_VALUE) 0 else min,
            maxNanos = if (max == Long.MIN_VALUE) 0 else max,
        )
    }

    /** Number of failures inside the runtime itself (should be 0). */
    @JvmStatic
    public val internalErrorCount: Long
        get() = registry.internalErrors.sum()

    internal fun sitesForTest(): Map<String, Site> = registry.sites

    // Random per process (java.lang.management is not available on Android).
    private val processTag: String = java.util.UUID.randomUUID().toString().substring(0, 8)

    private fun processTag(): String = processTag

    private fun installShutdownFlush() {
        if (!shutdownHookInstalled.compareAndSet(false, true)) return
        try {
            Runtime.getRuntime().addShutdownHook(Thread({ flush() }, "performance-guard-flush"))
        } catch (t: Throwable) {
            registry.internalErrors.increment()
        }
    }
}

/** Hook for platform tracing (Perfetto/systrace on Android). Must be cheap and never throw. */
public interface Tracer {
    public fun begin(site: Site, startNanos: Long)
    public fun end(site: Site, startNanos: Long)

    public companion object {
        public val NONE: Tracer = object : Tracer {
            override fun begin(site: Site, startNanos: Long) = Unit
            override fun end(site: Site, startNanos: Long) = Unit
        }
    }
}

/** Point-in-time counters for one guarded function. Durations cover successful calls only. */
public data class SiteSnapshot(
    val id: String,
    val module: String,
    val isSuspend: Boolean,
    val invocations: Long,
    val sampled: Long,
    val failures: Long,
    val cancelled: Long,
    val minNanos: Long,
    val maxNanos: Long,
)
