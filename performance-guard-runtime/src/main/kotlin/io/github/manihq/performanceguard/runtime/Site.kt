package io.github.manihq.performanceguard.runtime

import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.LongAdder

/**
 * One instrumented function. The compiler plugin creates exactly one Site per guarded
 * function, stored in a static field, and calls [enter] / [exit] around the body:
 *
 * ```
 * val t = site.enter()
 * var outcome = Outcome.SUCCESS
 * try { body } catch (e: Throwable) { outcome = PerformanceGuardRuntime.classify(e); throw e }
 * finally { site.exit(t, outcome) }
 * ```
 *
 * Hot-path rules: no allocation, no locks, no reflection, no I/O, never throws.
 */
public class Site internal constructor(
    public val id: String,
    public val module: String,
    flags: Int,
    samplingRate: Double,
    private val runtime: PerformanceGuardRuntime.Registry,
) {
    public val isSuspend: Boolean = flags and Flags.SUSPEND != 0
    private val tracing: Boolean = flags and Flags.TRACING != 0
    /** Name used for platform trace sections (at most 127 characters). */
    public val traceName: String = traceSectionName(id)

    private val sampleEvery: Long
    private val sampleProbability: Double
    private val sampleCounter = AtomicLong()

    init {
        val rate = if (samplingRate.isNaN()) 1.0 else samplingRate.coerceIn(0.0, 1.0)
        val inverse = if (rate > 0) 1.0 / rate else 0.0
        // Rates like 0.5, 0.1, 0.01 are handled with a cheap counter; others with a random draw.
        sampleEvery = when {
            rate >= 1.0 -> 1
            rate <= 0.0 -> 0
            kotlin.math.abs(inverse - Math.rint(inverse)) < 1e-9 -> Math.rint(inverse).toLong()
            else -> -1
        }
        sampleProbability = rate
    }

    internal val invocations = LongAdder()
    internal val sampled = LongAdder()
    internal val failures = LongAdder()
    internal val cancelled = LongAdder()
    internal val successSum = LongAdder()
    internal val min = AtomicLong(Long.MAX_VALUE)
    internal val max = AtomicLong(Long.MIN_VALUE)

    @Volatile
    private var histogram: LogHistogram? = null

    /** Returns a start token: `System.nanoTime()` when this call is measured, `0` otherwise. */
    public fun enter(): Long {
        if (!runtime.enabled) return 0L
        invocations.increment()
        if (!shouldSample()) return 0L
        var now = System.nanoTime()
        if (now == 0L) now = 1L // 0 is reserved for "not measured"
        if (tracing) runtime.tracer.begin(this, now)
        return now
    }

    /** Records the call started at [start]. Does nothing for an unmeasured call. Never throws. */
    public fun exit(start: Long, outcome: Int) {
        if (start == 0L) return
        try {
            val duration = System.nanoTime() - start
            if (tracing) runtime.tracer.end(this, start)
            sampled.increment()
            when (outcome) {
                Outcome.SUCCESS -> recordSuccess(duration)
                Outcome.CANCELLED -> cancelled.increment()
                else -> failures.increment()
            }
            runtime.buffer?.offer(this, duration, outcome)
        } catch (t: Throwable) {
            runtime.internalErrors.increment()
        }
    }

    private fun recordSuccess(duration: Long) {
        val d = if (duration < 0) 0 else duration
        histogramOrCreate().record(d)
        successSum.add(d)
        updateMin(d)
        updateMax(d)
    }

    private fun shouldSample(): Boolean = when (sampleEvery) {
        1L -> true
        0L -> false
        -1L -> ThreadLocalRandom.current().nextDouble() < sampleProbability
        else -> sampleCounter.incrementAndGet() % sampleEvery == 0L
    }

    private fun histogramOrCreate(): LogHistogram {
        histogram?.let { return it }
        synchronized(this) { // once per site, on the first measured call
            return histogram ?: LogHistogram().also { histogram = it }
        }
    }

    /** Clears all measurements of this site (used by [PerformanceGuardRuntime.reset]). */
    internal fun reset() {
        synchronized(this) { histogram = null }
        invocations.reset()
        sampled.reset()
        failures.reset()
        cancelled.reset()
        successSum.reset()
        min.set(Long.MAX_VALUE)
        max.set(Long.MIN_VALUE)
        sampleCounter.set(0)
    }

    internal fun histogramSnapshot(): List<LongArray> = histogram?.snapshot() ?: emptyList()

    private fun updateMin(d: Long) {
        while (true) {
            val current = min.get()
            if (d >= current || min.compareAndSet(current, d)) return
        }
    }

    private fun updateMax(d: Long) {
        while (true) {
            val current = max.get()
            if (d <= current || max.compareAndSet(current, d)) return
        }
    }

    public object Flags {
        public const val SUSPEND: Int = 1
        public const val TRACING: Int = 2
        public const val BUFFER_DROP_OLDEST: Int = 4
    }

    private companion object {
        const val MAX_TRACE_NAME = 127

        /** Trace section names are limited to 127 chars; long ones keep a stable hash suffix. */
        fun traceSectionName(id: String): String {
            val name = "PG:" + io.github.manihq.performanceguard.runtime.displayNameOf(id)
            if (name.length <= MAX_TRACE_NAME) return name
            val hash = Integer.toHexString(id.hashCode())
            return name.take(MAX_TRACE_NAME - hash.length - 1) + "~" + hash
        }
    }
}

/** Outcome codes passed from instrumented code to [Site.exit]. */
public object Outcome {
    public const val SUCCESS: Int = 0
    public const val FAILURE: Int = 1
    public const val CANCELLED: Int = 2
}

internal fun displayNameOf(id: String): String {
    val hash = id.indexOf('#')
    if (hash < 0) return id
    val owner = id.substring(0, hash).substringAfterLast('.')
    val member = id.substring(hash + 1).substringBefore('(')
    return if (owner.isEmpty() || owner.first().isLowerCase()) member else "$owner#$member"
}
