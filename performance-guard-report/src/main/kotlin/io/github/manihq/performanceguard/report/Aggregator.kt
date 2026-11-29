package io.github.manihq.performanceguard.report

import java.io.File

/**
 * Builds one [Report] from every module's KSP manifests and every raw-results file
 * written by the runtime (any number of processes, test tasks and devices).
 *
 * - Results for the same ID are merged exactly (counters added, histograms merged).
 * - An ID declared by two different modules is an error (it would make comparisons ambiguous).
 * - Guarded functions that never ran are listed as `notExercised`.
 */
public object Aggregator {

    private class SiteAccumulator(val id: String, var module: String, var isSuspend: Boolean) {
        var invocations = 0L
        var sampled = 0L
        var failures = 0L
        var cancelled = 0L
        var successSum = 0L
        var min = Long.MAX_VALUE
        var max = Long.MIN_VALUE
        var histogram = Histogram()
    }

    public fun aggregate(manifestFiles: Collection<File>, resultFiles: Collection<File>, buildId: String): Report {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        // id -> module, from KSP manifests
        val declared = sortedMapOf<String, String>()
        val displayNames = HashMap<String, String>()
        for (file in manifestFiles.sortedBy { it.path }) {
            val root = parseObject(file, errors) ?: continue
            for (item in root.list("functions")) {
                @Suppress("UNCHECKED_CAST")
                val f = item as Map<String, Any?>
                val id = f.str("id")
                val module = f.strOrNull("module") ?: root.strOrNull("module") ?: ""
                val previous = declared.putIfAbsent(id, module)
                if (previous != null && previous != module) {
                    errors += "Duplicate ID '$id' declared in modules $previous and $module. Give one a unique @PerformanceGuard(name = ...)."
                }
                f.strOrNull("displayName")?.let { displayNames[id] = it }
            }
        }

        val sites = sortedMapOf<String, SiteAccumulator>()
        val environments = mutableListOf<Map<String, String>>()
        var dropped = 0L
        var internalErrors = 0L
        for (file in resultFiles.sortedBy { it.path }) {
            val root = parseObject(file, errors) ?: continue
            try {
                checkSchema(root, "raw-results")
            } catch (e: Json.ParseException) {
                errors += "${file.name}: ${e.message}"
                continue
            }
            environments += root.obj("environment").mapValues { it.value.toString() }
            dropped += root.long("droppedEvents")
            internalErrors += root.long("internalErrors")
            for (item in root.list("sites")) {
                @Suppress("UNCHECKED_CAST")
                val s = item as Map<String, Any?>
                val id = s.str("id")
                val acc = sites.getOrPut(id) { SiteAccumulator(id, s.strOrNull("module") ?: "", s.bool("suspend")) }
                acc.invocations += s.long("invocations")
                acc.sampled += s.long("sampled")
                acc.failures += s.long("failures")
                acc.cancelled += s.long("cancelled")
                acc.successSum += s.long("successSumNanos")
                val histogram = readHistogram(s.obj("histogram"))
                if (histogram.total > 0) {
                    acc.min = minOf(acc.min, s.long("minNanos"))
                    acc.max = maxOf(acc.max, s.long("maxNanos"))
                    acc.histogram = acc.histogram.merge(histogram)
                }
            }
        }

        val environment = environments.firstOrNull().orEmpty()
        if (environments.distinct().size > 1) {
            warnings += "Results come from ${environments.distinct().size} different environments; comparisons may be noisy."
        }
        if (dropped > 0) warnings += "$dropped raw events were dropped because the event buffer was full."
        if (internalErrors > 0) warnings += "The runtime reported $internalErrors internal errors; some measurements may be missing."

        val metrics = sites.values.map { acc ->
            val module = declared[acc.id] ?: acc.module
            val count = acc.histogram.total
            val min = if (count == 0L) 0 else acc.min
            val max = if (count == 0L) 0 else acc.max
            Metric(
                id = acc.id,
                displayName = displayNames[acc.id] ?: shortName(acc.id),
                module = module,
                isSuspend = acc.isSuspend,
                invocations = acc.invocations,
                sampled = acc.sampled,
                failures = acc.failures,
                cancelled = acc.cancelled,
                count = count,
                minNanos = min,
                maxNanos = max,
                meanNanos = if (count == 0L) 0 else acc.successSum / count,
                p50Nanos = acc.histogram.quantile(0.50, min, max),
                p90Nanos = acc.histogram.quantile(0.90, min, max),
                p95Nanos = acc.histogram.quantile(0.95, min, max),
                p99Nanos = acc.histogram.quantile(0.99, min, max),
                histogram = acc.histogram,
            )
        }
        val notExercised = declared.keys.filter { it !in sites }

        return Report(
            buildId = buildId,
            createdAt = Report.now(),
            environment = environment,
            metrics = metrics,
            notExercised = notExercised,
            errors = errors,
            warnings = warnings,
            droppedEvents = dropped,
            internalErrors = internalErrors,
        )
    }

    /** Expands directories into the JSON files they contain. */
    public fun jsonFiles(paths: Collection<File>): List<File> = paths.flatMap { path ->
        when {
            path.isDirectory -> path.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
            path.isFile -> listOf(path)
            else -> emptyList()
        }
    }.distinct()

    private fun parseObject(file: File, errors: MutableList<String>): Map<String, Any?>? = try {
        @Suppress("UNCHECKED_CAST")
        Json.parse(file.readText()) as? Map<String, Any?> ?: run {
            errors += "${file.name}: not a JSON object"
            null
        }
    } catch (e: Exception) {
        errors += "${file.name}: ${e.message}"
        null
    }

    internal fun shortName(id: String): String {
        val hash = id.indexOf('#')
        if (hash < 0) return id
        val owner = id.substring(0, hash).substringAfterLast('.')
        val member = id.substring(hash + 1).substringBefore('(')
        return if (owner.isEmpty() || owner.first().isLowerCase()) member else "$owner#$member"
    }
}
