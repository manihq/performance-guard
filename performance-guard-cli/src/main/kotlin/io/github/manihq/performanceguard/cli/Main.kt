package io.github.manihq.performanceguard.cli

import io.github.manihq.performanceguard.report.Aggregator
import io.github.manihq.performanceguard.report.Baseline
import io.github.manihq.performanceguard.report.CompareConfig
import io.github.manihq.performanceguard.report.Comparator
import io.github.manihq.performanceguard.report.Json
import io.github.manihq.performanceguard.report.Percentile
import io.github.manihq.performanceguard.report.Report
import io.github.manihq.performanceguard.report.Status
import io.github.manihq.performanceguard.report.TextRenderer
import java.io.File
import java.io.PrintStream
import kotlin.system.exitProcess

/** Exit codes, stable for CI scripts. */
object ExitCode {
    const val OK = 0
    const val REGRESSION = 1
    const val USAGE = 2
    const val INVALID_INPUT = 3
}

fun main(args: Array<String>) {
    exitProcess(Cli(System.out, System.err).run(args))
}

class UsageException(message: String) : Exception(message)

class Cli(private val out: PrintStream, private val err: PrintStream) {

    fun run(args: Array<String>): Int {
        if (args.isEmpty() || args[0] in setOf("-h", "--help", "help")) {
            out.println(USAGE)
            return if (args.isEmpty()) ExitCode.USAGE else ExitCode.OK
        }
        return try {
            val options = parseOptions(args.drop(1))
            when (args[0]) {
                "report" -> report(options)
                "compare" -> compare(options)
                "baseline" -> baseline(options)
                else -> throw UsageException("Unknown command '${args[0]}'")
            }
        } catch (e: UsageException) {
            err.println("error: ${e.message}")
            err.println()
            err.println(USAGE)
            ExitCode.USAGE
        } catch (e: Json.ParseException) {
            err.println("error: invalid input: ${e.message}")
            ExitCode.INVALID_INPUT
        } catch (e: java.io.IOException) {
            err.println("error: ${e.message}")
            ExitCode.INVALID_INPUT
        }
    }

    /** report --results <dir|file>... [--manifests <dir|file>...] --out <file> [--build-id <id>] */
    private fun report(o: Options): Int {
        val results = Aggregator.jsonFiles(o.files("results"))
        val manifests = Aggregator.jsonFiles(o.files("manifests")).filter { it.invariantSeparatorsPath.contains("META-INF/performance-guard/") || o.has("manifests-any") }
        if (results.isEmpty()) throw UsageException("no raw result files found in ${o.all("results")}")
        val report = Aggregator.aggregate(manifests, results, o.single("build-id") ?: "local")
        val target = File(o.required("out"))
        target.parentFile?.mkdirs()
        target.writeText(report.toJson() + "\n")
        out.print(TextRenderer.renderReport(report))
        out.println()
        out.println("Report written to ${target.path}")
        return if (report.errors.isEmpty()) ExitCode.OK else ExitCode.INVALID_INPUT
    }

    /** compare --report <file> --baseline <file> [--threshold p95=0.15]... [--min-samples 30] [--noise-floor-ms 1] [--warn-at 0.5] */
    private fun compare(o: Options): Int {
        val report = Report.read(existing(o.required("report")))
        val baseline = Baseline.read(existing(o.required("baseline")))
        val result = Comparator.compare(report, baseline, config(o))
        out.print(TextRenderer.renderComparison(result))
        return if (result.status == Status.FAIL) ExitCode.REGRESSION else ExitCode.OK
    }

    /** baseline --report <file> --out <file> */
    private fun baseline(o: Options): Int {
        val report = Report.read(existing(o.required("report")))
        val target = File(o.required("out"))
        val baseline = Baseline.from(report)
        baseline.write(target)
        out.println("Baseline with ${baseline.metrics.size} functions written to ${target.path}")
        return ExitCode.OK
    }

    private fun config(o: Options): CompareConfig {
        val defaults = CompareConfig()
        val thresholds = o.all("threshold").takeIf { it.isNotEmpty() }?.associate { spec ->
            val (name, value) = spec.split('=', limit = 2).takeIf { it.size == 2 }
                ?: throw UsageException("--threshold expects <percentile>=<fraction>, e.g. p95=0.15")
            val percentile = Percentile.values().firstOrNull { it.label.equals(name, ignoreCase = true) }
                ?: throw UsageException("unknown percentile '$name' (use p50, p90, p95 or p99)")
            percentile to (value.toDoubleOrNull()?.takeIf { it >= 0 } ?: throw UsageException("invalid threshold '$value'"))
        } ?: defaults.thresholds
        return CompareConfig(
            thresholds = thresholds,
            warnAt = o.double("warn-at") ?: defaults.warnAt,
            minimumSamples = o.single("min-samples")?.let { it.toLongOrNull() ?: throw UsageException("invalid --min-samples '$it'") } ?: defaults.minimumSamples,
            noiseFloorNanos = o.double("noise-floor-ms")?.let { (it * 1_000_000).toLong() } ?: defaults.noiseFloorNanos,
        )
    }

    private fun existing(path: String): File = File(path).also {
        if (!it.isFile) throw java.io.FileNotFoundException("file not found: $path")
    }

    class Options(private val values: Map<String, List<String>>) {
        fun has(name: String) = name in values
        fun all(name: String): List<String> = values[name].orEmpty()
        fun single(name: String): String? = all(name).lastOrNull()
        fun required(name: String): String = single(name) ?: throw UsageException("missing --$name")
        fun files(name: String): List<File> = all(name).map(::File)
        fun double(name: String): Double? = single(name)?.let { it.toDoubleOrNull() ?: throw UsageException("invalid --$name '$it'") }
    }

    private fun parseOptions(args: List<String>): Options {
        val values = LinkedHashMap<String, MutableList<String>>()
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            if (!arg.startsWith("--")) throw UsageException("unexpected argument '$arg'")
            val name = arg.removePrefix("--").substringBefore('=')
            val inline = arg.substringAfter('=', missingDelimiterValue = "").takeIf { '=' in arg }
            val list = values.getOrPut(name) { mutableListOf() }
            if (inline != null) {
                list += inline
                i++
                continue
            }
            // Flags may take several values: --results a b c
            var j = i + 1
            while (j < args.size && !args[j].startsWith("--")) list += args[j++]
            i = j
        }
        return Options(values)
    }

    companion object {
        val USAGE = """
            Usage: performance-guard <command> [options]

            Commands:
              report    Merge raw results (and KSP manifests) into performance-report.json
                          --results <dir|file>...   raw-results-*.json files or folders (required)
                          --manifests <dir|file>... folders containing META-INF/performance-guard/*.json
                          --out <file>              where to write the report (required)
                          --build-id <id>           e.g. a git commit
              compare   Compare a report with a baseline; exits 1 on regression
                          --report <file> --baseline <file>
                          --threshold p95=0.15      allowed growth per percentile (repeatable)
                          --min-samples 30          fewer samples never fail
                          --noise-floor-ms 1        ignore smaller absolute changes
                          --warn-at 0.5             warn above this fraction of a threshold
              baseline  Turn a report into a baseline file
                          --report <file> --out <file>

            Exit codes: 0 pass, 1 regression, 2 usage error, 3 invalid input
        """.trimIndent()
    }
}
