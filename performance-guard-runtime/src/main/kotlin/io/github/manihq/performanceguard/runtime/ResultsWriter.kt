package io.github.manihq.performanceguard.runtime

/**
 * Writes the raw-results file (schema v1). Hand-written on purpose: the runtime ships
 * inside apps and must not pull in a JSON library. Only runs on flush, never per call.
 *
 * ```json
 * { "schemaVersion": 1, "kind": "raw-results", "createdAtMillis": 0,
 *   "environment": { "runtime": "art", ... }, "internalErrors": 0, "droppedEvents": 0,
 *   "sites": [ { "id": "...", "module": ":app", "suspend": false, "invocations": 10,
 *                "sampled": 10, "failures": 0, "cancelled": 0, "successSumNanos": 123,
 *                "minNanos": 1, "maxNanos": 9,
 *                "histogram": { "layout": "log32", "buckets": [[index, count], ...] } } ],
 *   "events": [ ["id", durationNanos, outcome], ... ] }
 * ```
 */
internal object ResultsWriter {

    const val SCHEMA_VERSION = 1

    fun write(sites: List<Site>, environment: Map<String, String>, registry: PerformanceGuardRuntime.Registry): String {
        val buffer = registry.buffer
        val events = buffer?.drain().orEmpty()
        val sb = StringBuilder(256 + sites.size * 256)
        sb.append("{\"schemaVersion\":").append(SCHEMA_VERSION)
        sb.append(",\"kind\":\"raw-results\"")
        sb.append(",\"createdAtMillis\":").append(System.currentTimeMillis())
        sb.append(",\"environment\":{")
        environment.entries.sortedBy { it.key }.forEachIndexed { i, (k, v) ->
            if (i > 0) sb.append(',')
            sb.string(k).append(':').string(v)
        }
        sb.append('}')
        sb.append(",\"internalErrors\":").append(registry.internalErrors.sum())
        sb.append(",\"droppedEvents\":").append(buffer?.dropped ?: 0)
        sb.append(",\"sites\":[")
        sites.sortedBy { it.id }.forEachIndexed { i, site ->
            if (i > 0) sb.append(',')
            writeSite(sb, site)
        }
        sb.append(']')
        sb.append(",\"events\":[")
        events.forEachIndexed { i, e ->
            if (i > 0) sb.append(',')
            sb.append('[').string(e.id).append(',').append(e.durationNanos).append(',').append(e.outcome).append(']')
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun writeSite(sb: StringBuilder, site: Site) {
        val buckets = site.histogramSnapshot()
        sb.append("{\"id\":").string(site.id)
        sb.append(",\"module\":").string(site.module)
        sb.append(",\"suspend\":").append(site.isSuspend)
        sb.append(",\"invocations\":").append(site.invocations.sum())
        sb.append(",\"sampled\":").append(site.sampled.sum())
        sb.append(",\"failures\":").append(site.failures.sum())
        sb.append(",\"cancelled\":").append(site.cancelled.sum())
        sb.append(",\"successSumNanos\":").append(site.successSum.sum())
        val min = site.min.get()
        val max = site.max.get()
        sb.append(",\"minNanos\":").append(if (min == Long.MAX_VALUE) 0 else min)
        sb.append(",\"maxNanos\":").append(if (max == Long.MIN_VALUE) 0 else max)
        sb.append(",\"histogram\":{\"layout\":\"").append(LogHistogram.LAYOUT).append("\",\"buckets\":[")
        buckets.forEachIndexed { i, b ->
            if (i > 0) sb.append(',')
            sb.append('[').append(b[0]).append(',').append(b[1]).append(']')
        }
        sb.append("]}}")
    }

    private fun StringBuilder.string(value: String): StringBuilder {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
        return this
    }
}
