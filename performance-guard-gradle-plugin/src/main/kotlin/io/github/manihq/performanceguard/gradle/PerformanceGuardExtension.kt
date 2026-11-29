package io.github.manihq.performanceguard.gradle

import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty

/**
 * ```kotlin
 * performanceGuard {
 *     enabled.set(true)                        // default: -PperformanceGuard=true
 *     variants.set(setOf("debug"))             // Android variants to instrument
 *     samplingRate.set(1.0)
 *     thresholds.put("p95", 0.15)              // fail when p95 grows by more than 15 %
 *     minimumSamples.set(30)
 *     noiseFloorMillis.set(1.0)
 *     baselineFile.set(file("performance-baseline.json"))
 * }
 * ```
 * Configure it once, in the root project.
 */
abstract class PerformanceGuardExtension {
    /** Instrument and measure. Off by default; `-PperformanceGuard=true` turns it on. */
    abstract val enabled: Property<Boolean>

    /** Android variants (e.g. `debug`, `benchmark`) whose code is instrumented. JVM modules always use `main`/`test`. */
    abstract val variants: SetProperty<String>

    /** Variants whose name contains "release" are refused unless this is true. */
    abstract val allowReleaseInstrumentation: Property<Boolean>

    /** Fraction of calls to measure, 0.0..1.0. */
    abstract val samplingRate: Property<Double>

    /** Emit Perfetto/systrace sections on Android. */
    abstract val tracing: Property<Boolean>

    /** Raw event buffer size; 0 (default) keeps histograms only. */
    abstract val bufferCapacity: Property<Int>

    /** `DROP_NEWEST` (default) or `DROP_OLDEST`. */
    abstract val bufferOverflow: Property<String>

    /** The committed baseline the check compares against. */
    abstract val baselineFile: RegularFileProperty

    /** Allowed relative growth per percentile: keys `p50`, `p90`, `p95`, `p99`. */
    abstract val thresholds: MapProperty<String, Double>

    /** Warn above this fraction of a threshold. */
    abstract val warnAt: Property<Double>

    /** Fewer successful samples than this never fail the check. */
    abstract val minimumSamples: Property<Int>

    /** Changes smaller than this (absolute) are ignored. */
    abstract val noiseFloorMillis: Property<Double>

    /** Fail the build on a regression (otherwise only report it). */
    abstract val failOnRegression: Property<Boolean>

    /** Application ID of the app on a device, for `performanceGuardPullDeviceResults`. */
    abstract val devicePackage: Property<String>

    /** Path to adb; defaults to `adb` on the PATH. */
    abstract val adbExecutable: Property<String>
}
