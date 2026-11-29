package io.github.manihq.performanceguard.ksp

import io.github.manihq.performanceguard.ids.PerformanceIds

/** One guarded function as recorded in the module manifest. */
data class ManifestEntry(
    val id: String,
    val displayName: String,
    val module: String,
    val packageName: String,
    val className: String?,
    val functionName: String,
    val sourceFile: String?,
    val line: Int?,
    val isSuspend: Boolean,
)

/**
 * Manifest format (schema v1), read by `performance-guard-report`:
 *
 * ```json
 * { "schemaVersion": 1, "kind": "manifest", "idFormat": 1, "module": ":feature-invoice",
 *   "functions": [ { "id": "...", "displayName": "...", "module": "...", "packageName": "...",
 *                    "className": "...", "functionName": "...", "sourceFile": "Repo.kt",
 *                    "line": 12, "suspend": true } ] }
 * ```
 * Entries are sorted by ID and contain no timestamps or absolute paths, so the file is
 * byte-identical across builds and machines.
 */
object Manifest {
    const val SCHEMA_VERSION = 1

    fun toJson(module: String, entries: List<ManifestEntry>): String = buildString {
        append("{\n  \"schemaVersion\": ").append(SCHEMA_VERSION)
        append(",\n  \"kind\": \"manifest\"")
        append(",\n  \"idFormat\": ").append(PerformanceIds.FORMAT_VERSION)
        append(",\n  \"module\": ").append(quote(module))
        append(",\n  \"functions\": [")
        entries.sortedBy { it.id }.forEachIndexed { i, e ->
            if (i > 0) append(',')
            append("\n    {")
            append("\"id\": ").append(quote(e.id))
            append(", \"displayName\": ").append(quote(e.displayName))
            append(", \"module\": ").append(quote(e.module))
            append(", \"packageName\": ").append(quote(e.packageName))
            append(", \"className\": ").append(e.className?.let(::quote) ?: "null")
            append(", \"functionName\": ").append(quote(e.functionName))
            append(", \"sourceFile\": ").append(e.sourceFile?.let(::quote) ?: "null")
            append(", \"line\": ").append(e.line?.toString() ?: "null")
            append(", \"suspend\": ").append(e.isSuspend)
            append('}')
        }
        append("\n  ]\n}\n")
    }

    private fun quote(value: String): String = buildString {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
        append('"')
    }
}
