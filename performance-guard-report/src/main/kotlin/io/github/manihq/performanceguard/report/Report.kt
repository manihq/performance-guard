package io.github.manihq.performanceguard.report

import java.io.File
import java.time.Instant

/** Aggregated metrics for one guarded function. Durations are successful calls only. */
public data class Metric(
    val id: String,
    val displayName: String,
    val module: String,
    val isSuspend: Boolean,
    val invocations: Long,
    val sampled: Long,
    val failures: Long,
    val cancelled: Long,
    val count: Long,
    val minNanos: Long,
    val maxNanos: Long,
    val meanNanos: Long,
    val p50Nanos: Long,
    val p90Nanos: Long,
    val p95Nanos: Long,
    val p99Nanos: Long,
    val histogram: Histogram,
) {
    public fun percentile(name: Percentile): Long = when (name) {
        Percentile.P50 -> p50Nanos
        Percentile.P90 -> p90Nanos
        Percentile.P95 -> p95Nanos
        Percentile.P99 -> p99Nanos
    }
}

public enum class Percentile(public val label: String, public val key: String) {
    P50("P50", "p50Nanos"), P90("P90", "p90Nanos"), P95("P95", "p95Nanos"), P99("P99", "p99Nanos")
}

/** `performance-report.json`, schema v1. */
public data class Report(
    val buildId: String,
    val createdAt: String,
    val environment: Map<String, String>,
    val metrics: List<Metric>,
    /** Guarded functions (from KSP manifests) that no test run called. */
    val notExercised: List<String>,
    /** Problems found while aggregating, e.g. the same ID declared in two modules. */
    val errors: List<String>,
    val warnings: List<String>,
    val droppedEvents: Long,
    val internalErrors: Long,
) {
    public fun toJson(): String = Json.write(
        linkedMapOf(
            "schemaVersion" to SCHEMA_VERSION,
            "kind" to "report",
            "buildId" to buildId,
            "createdAt" to createdAt,
            "environment" to environment.toSortedMap(),
            "droppedEvents" to droppedEvents,
            "internalErrors" to internalErrors,
            "errors" to errors,
            "warnings" to warnings,
            "notExercised" to notExercised,
            "metrics" to metrics.map { m ->
                linkedMapOf(
                    "id" to m.id,
                    "displayName" to m.displayName,
                    "module" to m.module,
                    "suspend" to m.isSuspend,
                    "invocations" to m.invocations,
                    "sampled" to m.sampled,
                    "count" to m.count,
                    "failures" to m.failures,
                    "cancelled" to m.cancelled,
                    "minNanos" to m.minNanos,
                    "maxNanos" to m.maxNanos,
                    "meanNanos" to m.meanNanos,
                    "p50Nanos" to m.p50Nanos,
                    "p90Nanos" to m.p90Nanos,
                    "p95Nanos" to m.p95Nanos,
                    "p99Nanos" to m.p99Nanos,
                    "histogram" to linkedMapOf(
                        "layout" to Histogram.LAYOUT,
                        "buckets" to m.histogram.buckets().map { (i, c) -> listOf(i, c) },
                    ),
                )
            },
        ),
    )

    public companion object {
        public const val SCHEMA_VERSION: Int = 1

        public fun read(file: File): Report = parse(file.readText())

        public fun parse(text: String): Report {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: throw Json.ParseException("Report must be a JSON object")
            checkSchema(root, "report")
            @Suppress("UNCHECKED_CAST")
            return Report(
                buildId = root.strOrNull("buildId") ?: "unknown",
                createdAt = root.strOrNull("createdAt") ?: "",
                environment = root.obj("environment").mapValues { it.value.toString() },
                metrics = root.list("metrics").map { item ->
                    val m = item as Map<String, Any?>
                    val histogram = readHistogram(m.obj("histogram"))
                    Metric(
                        id = m.str("id"),
                        displayName = m.strOrNull("displayName") ?: m.str("id"),
                        module = m.strOrNull("module") ?: "",
                        isSuspend = m.bool("suspend"),
                        invocations = m.long("invocations"),
                        sampled = m.long("sampled"),
                        failures = m.long("failures"),
                        cancelled = m.long("cancelled"),
                        count = m.long("count"),
                        minNanos = m.long("minNanos"),
                        maxNanos = m.long("maxNanos"),
                        meanNanos = m.long("meanNanos"),
                        p50Nanos = m.long("p50Nanos"),
                        p90Nanos = m.long("p90Nanos"),
                        p95Nanos = m.long("p95Nanos"),
                        p99Nanos = m.long("p99Nanos"),
                        histogram = histogram,
                    )
                },
                notExercised = root.list("notExercised").map { it.toString() },
                errors = root.list("errors").map { it.toString() },
                warnings = root.list("warnings").map { it.toString() },
                droppedEvents = root.long("droppedEvents"),
                internalErrors = root.long("internalErrors"),
            )
        }

        internal fun now(): String = Instant.now().toString()
    }
}

internal fun readHistogram(json: Map<String, Any?>): Histogram {
    val layout = json.strOrNull("layout") ?: Histogram.LAYOUT
    if (layout != Histogram.LAYOUT) throw Json.ParseException("Unsupported histogram layout '$layout'")
    val h = Histogram()
    json.list("buckets").forEach { pair ->
        val p = pair as? List<*> ?: return@forEach
        h.add((p[0] as Number).toInt(), (p[1] as Number).toLong())
    }
    return h
}

internal fun checkSchema(root: Map<String, Any?>, expectedKind: String) {
    val version = root.longOrNull("schemaVersion") ?: throw Json.ParseException("Missing schemaVersion")
    if (version > Report.SCHEMA_VERSION) {
        throw Json.ParseException(
            "This file uses schemaVersion $version, but this Performance Guard only understands " +
                "${Report.SCHEMA_VERSION}. Update Performance Guard.",
        )
    }
    val kind = root.strOrNull("kind")
    if (kind != null && kind != expectedKind) throw Json.ParseException("Expected a '$expectedKind' file but got '$kind'")
}
