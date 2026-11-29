package io.github.manihq.performanceguard.report

import java.util.Locale

/** Plain-text output for terminals and CI logs. */
public object TextRenderer {

    public fun renderReport(report: Report): String = buildString {
        appendLine("Performance Guard report (${report.metrics.size} functions)")
        appendLine()
        val rows = report.metrics.map { m ->
            listOf(m.displayName, m.count.toString(), ms(m.p50Nanos), ms(m.p90Nanos), ms(m.p95Nanos), ms(m.p99Nanos), ms(m.maxNanos), m.failures.toString())
        }
        append(table(listOf("Function", "Calls", "P50", "P90", "P95", "P99", "Max", "Failures"), rows))
        footer(report.notExercised, report.warnings, report.errors)
    }

    public fun renderComparison(result: ComparisonResult): String = buildString {
        appendLine("Performance Guard: ${result.status}")
        appendLine()
        if (result.environmentMismatch.isNotEmpty()) {
            appendLine("Environment differs from the baseline, so regressions are not enforced:")
            result.environmentMismatch.forEach { appendLine("  $it") }
            appendLine()
        }
        val rows = result.comparisons.map { c ->
            val main = c.changes.lastOrNull()
            listOf(
                c.status.name,
                c.displayName,
                main?.let { "${it.percentile.label} ${ms(it.baselineNanos)} → ${ms(it.currentNanos)}" } ?: "",
                c.reason,
            )
        }
        append(table(listOf("Status", "Function", "Change", "Detail"), rows))
        appendLine()
        val counts = Status.values().filter { result.count(it) > 0 }.joinToString(", ") { "${result.count(it)} ${it.name}" }
        appendLine("Summary: ${counts.ifEmpty { "nothing to compare" }}")
        if (result.reportErrors.isNotEmpty()) {
            appendLine()
            appendLine("Errors:")
            result.reportErrors.forEach { appendLine("  $it") }
        }
    }

    private fun StringBuilder.footer(notExercised: List<String>, warnings: List<String>, errors: List<String>) {
        if (notExercised.isNotEmpty()) {
            appendLine()
            appendLine("Not exercised by any test (${notExercised.size}):")
            notExercised.forEach { appendLine("  $it") }
        }
        if (warnings.isNotEmpty()) {
            appendLine()
            warnings.forEach { appendLine("Warning: $it") }
        }
        if (errors.isNotEmpty()) {
            appendLine()
            errors.forEach { appendLine("Error: $it") }
        }
    }

    public fun ms(nanos: Long): String = when {
        nanos >= 1_000_000_000 -> String.format(Locale.ROOT, "%.2fs", nanos / 1e9)
        nanos >= 1_000_000 -> String.format(Locale.ROOT, "%.1fms", nanos / 1e6)
        nanos >= 1_000 -> String.format(Locale.ROOT, "%.0fµs", nanos / 1e3)
        else -> "${nanos}ns"
    }

    private fun table(header: List<String>, rows: List<List<String>>): String {
        val widths = header.indices.map { i -> (rows.map { it[i].length } + header[i].length).max() }
        fun line(cells: List<String>) = cells.mapIndexed { i, c -> c.padEnd(widths[i]) }.joinToString("  ").trimEnd()
        return buildString {
            appendLine(line(header))
            appendLine(widths.joinToString("  ") { "-".repeat(it) })
            rows.forEach { appendLine(line(it)) }
        }
    }
}
