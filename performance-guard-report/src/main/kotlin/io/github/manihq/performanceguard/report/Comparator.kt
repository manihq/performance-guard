package io.github.manihq.performanceguard.report

public enum class Status { PASS, WARNING, FAIL, INSUFFICIENT_DATA, NEW, REMOVED, ENV_MISMATCH }

/**
 * Regression rules. A percentile regresses when it grew by more than its threshold *and*
 * by more than [noiseFloorNanos] in absolute terms (so 40 µs → 60 µs doesn't fail a build).
 */
public data class CompareConfig(
    /** Allowed relative growth per percentile, e.g. P95 to 0.10 = "fail above +10 %". */
    val thresholds: Map<Percentile, Double> = mapOf(Percentile.P50 to 0.10, Percentile.P95 to 0.15),
    /** Fraction of a threshold at which a WARNING is raised (0.5 = half of the allowed growth). */
    val warnAt: Double = 0.5,
    /** Fewer successful samples than this on either side → INSUFFICIENT_DATA, never FAIL. */
    val minimumSamples: Long = 30,
    val noiseFloorNanos: Long = 1_000_000,
    /** Environment keys that must match between baseline and current run. */
    val environmentKeys: List<String> = listOf("runtime", "vm", "arch", "deviceModel", "sdkInt", "abi"),
)

public data class PercentileChange(
    val percentile: Percentile,
    val baselineNanos: Long,
    val currentNanos: Long,
    val threshold: Double,
) {
    public val deltaNanos: Long get() = currentNanos - baselineNanos
    public val ratio: Double get() = if (baselineNanos <= 0) 0.0 else deltaNanos.toDouble() / baselineNanos
}

public data class Comparison(
    val id: String,
    val displayName: String,
    val status: Status,
    val changes: List<PercentileChange>,
    val currentCount: Long,
    val baselineCount: Long,
    val reason: String,
)

public data class ComparisonResult(
    val status: Status,
    val comparisons: List<Comparison>,
    val environmentMismatch: List<String>,
    val reportErrors: List<String>,
) {
    public val failed: Boolean get() = status == Status.FAIL
    public fun count(status: Status): Int = comparisons.count { it.status == status }
}

public object Comparator {

    public fun compare(current: Report, baseline: Baseline, config: CompareConfig = CompareConfig()): ComparisonResult {
        val mismatch = config.environmentKeys.mapNotNull { key ->
            val b = baseline.environment[key]
            val c = current.environment[key]
            if (b != null && c != null && b != c) "$key: baseline=$b current=$c" else null
        }

        val comparisons = mutableListOf<Comparison>()
        val currentById = current.metrics.associateBy { it.id }
        for (metric in current.metrics.sortedBy { it.id }) {
            val base = baseline.metrics[metric.id]
            comparisons += when {
                base == null -> Comparison(metric.id, metric.displayName, Status.NEW, emptyList(), metric.count, 0, "not in baseline")
                mismatch.isNotEmpty() -> Comparison(metric.id, metric.displayName, Status.ENV_MISMATCH, changes(metric, base, config), metric.count, base.count, "environment differs from baseline")
                else -> judge(metric, base, config)
            }
        }
        for (id in baseline.metrics.keys.sorted()) {
            if (id !in currentById) {
                val e = baseline.metrics.getValue(id)
                val reason = if (id in current.notExercised) "declared but not exercised in this run" else "no longer measured"
                comparisons += Comparison(id, Aggregator.shortName(id), Status.REMOVED, emptyList(), 0, e.count, reason)
            }
        }

        val overall = when {
            current.errors.isNotEmpty() -> Status.FAIL
            comparisons.any { it.status == Status.FAIL } -> Status.FAIL
            mismatch.isNotEmpty() -> Status.ENV_MISMATCH
            comparisons.any { it.status == Status.WARNING } -> Status.WARNING
            else -> Status.PASS
        }
        return ComparisonResult(overall, comparisons, mismatch, current.errors)
    }

    private fun changes(metric: Metric, base: Baseline.Entry, config: CompareConfig) =
        config.thresholds.toSortedMap().map { (p, t) -> PercentileChange(p, base.percentile(p), metric.percentile(p), t) }

    private fun judge(metric: Metric, base: Baseline.Entry, config: CompareConfig): Comparison {
        val changes = changes(metric, base, config)
        if (metric.count < config.minimumSamples || base.count < config.minimumSamples) {
            return Comparison(
                metric.id, metric.displayName, Status.INSUFFICIENT_DATA, changes, metric.count, base.count,
                "needs ${config.minimumSamples} samples (current ${metric.count}, baseline ${base.count})",
            )
        }
        var status = Status.PASS
        var reason = "within thresholds"
        for (c in changes) {
            if (c.deltaNanos <= config.noiseFloorNanos) continue
            when {
                c.ratio > c.threshold -> {
                    status = Status.FAIL
                    reason = "${c.percentile.label} +${pct(c.ratio)} (limit +${pct(c.threshold)})"
                    break
                }
                c.ratio > c.threshold * config.warnAt && status == Status.PASS -> {
                    status = Status.WARNING
                    reason = "${c.percentile.label} +${pct(c.ratio)} (limit +${pct(c.threshold)})"
                }
            }
        }
        return Comparison(metric.id, metric.displayName, status, changes, metric.count, base.count, reason)
    }

    internal fun pct(ratio: Double): String = String.format(java.util.Locale.ROOT, "%.1f%%", ratio * 100)
}
