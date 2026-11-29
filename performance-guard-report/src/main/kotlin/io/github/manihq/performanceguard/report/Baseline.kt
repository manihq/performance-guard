package io.github.manihq.performanceguard.report

import java.io.File

/**
 * `performance-baseline.json`: the percentiles of a known-good build. Only what comparisons
 * need is stored, so the file stays small and readable in code review.
 *
 * Not to be confused with an Android *Baseline Profile*, which is an ahead-of-time
 * compilation hint that makes code faster. This file records how fast code was, so a
 * later build can be checked against it.
 */
public data class Baseline(
    val buildId: String,
    val createdAt: String,
    val environment: Map<String, String>,
    val metrics: Map<String, Entry>,
) {
    public data class Entry(
        val count: Long,
        val p50Nanos: Long,
        val p90Nanos: Long,
        val p95Nanos: Long,
        val p99Nanos: Long,
    ) {
        public fun percentile(p: Percentile): Long = when (p) {
            Percentile.P50 -> p50Nanos
            Percentile.P90 -> p90Nanos
            Percentile.P95 -> p95Nanos
            Percentile.P99 -> p99Nanos
        }
    }

    public fun toJson(): String = Json.write(
        linkedMapOf(
            "schemaVersion" to Report.SCHEMA_VERSION,
            "kind" to "baseline",
            "buildId" to buildId,
            "createdAt" to createdAt,
            "environment" to environment.toSortedMap(),
            "metrics" to metrics.toSortedMap().mapValues { (_, e) ->
                linkedMapOf(
                    "count" to e.count,
                    "p50Nanos" to e.p50Nanos,
                    "p90Nanos" to e.p90Nanos,
                    "p95Nanos" to e.p95Nanos,
                    "p99Nanos" to e.p99Nanos,
                )
            },
        ),
    )

    public fun write(file: File) {
        file.parentFile?.mkdirs()
        file.writeText(toJson() + "\n")
    }

    public companion object {
        /** A new baseline from a report. Functions with no successful samples are skipped. */
        public fun from(report: Report): Baseline = Baseline(
            buildId = report.buildId,
            createdAt = report.createdAt,
            environment = report.environment,
            metrics = report.metrics.filter { it.count > 0 }.associate { m ->
                m.id to Entry(m.count, m.p50Nanos, m.p90Nanos, m.p95Nanos, m.p99Nanos)
            },
        )

        public fun read(file: File): Baseline = parse(file.readText())

        public fun parse(text: String): Baseline {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: throw Json.ParseException("Baseline must be a JSON object")
            checkSchema(root, "baseline")
            return Baseline(
                buildId = root.strOrNull("buildId") ?: "unknown",
                createdAt = root.strOrNull("createdAt") ?: "",
                environment = root.obj("environment").mapValues { it.value.toString() },
                metrics = root.obj("metrics").mapValues { (_, v) ->
                    @Suppress("UNCHECKED_CAST")
                    val m = v as Map<String, Any?>
                    Entry(m.long("count"), m.long("p50Nanos"), m.long("p90Nanos"), m.long("p95Nanos"), m.long("p99Nanos"))
                },
            )
        }
    }
}
