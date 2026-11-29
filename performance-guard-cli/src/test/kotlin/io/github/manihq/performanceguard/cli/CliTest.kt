package io.github.manihq.performanceguard.cli

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class CliTest {

    @get:Rule val temp = TemporaryFolder()

    private fun run(vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = Cli(PrintStream(out), PrintStream(out)).run(arrayOf(*args))
        return code to out.toString()
    }

    /** Raw results with [count] calls of [ms] milliseconds each (log32 bucket of the value). */
    private fun raw(name: String, ms: Long, count: Int = 50): File {
        val nanos = ms * 1_000_000
        val bucket = 32 + (63 - java.lang.Long.numberOfLeadingZeros(nanos) - 5) * 32 +
            ((nanos ushr (63 - java.lang.Long.numberOfLeadingZeros(nanos) - 5)) and 31).toInt()
        return File(temp.root, name).apply {
            writeText(
                """{"schemaVersion":1,"kind":"raw-results","environment":{"runtime":"jvm"},"sites":[
                {"id":"app.Repo#load()","module":":app","suspend":false,"invocations":$count,"sampled":$count,
                 "failures":0,"cancelled":0,"successSumNanos":${nanos * count},"minNanos":$nanos,"maxNanos":$nanos,
                 "histogram":{"layout":"log32","buckets":[[$bucket,$count]]}}]}""",
            )
        }
    }

    @Test
    fun `full flow passes, then fails after a slowdown`() {
        val dir = temp.root
        raw("fast.json", 10)
        assertEquals(0, run("report", "--results", "$dir/fast.json", "--out", "$dir/report.json").first)
        assertEquals(0, run("baseline", "--report", "$dir/report.json", "--out", "$dir/baseline.json").first)

        val (same, sameOut) = run("compare", "--report", "$dir/report.json", "--baseline", "$dir/baseline.json")
        assertEquals(sameOut, ExitCode.OK, same)
        assertTrue(sameOut, sameOut.contains("Performance Guard: PASS"))

        raw("slow.json", 20)
        run("report", "--results", "$dir/slow.json", "--out", "$dir/slow-report.json")
        val (code, output) = run("compare", "--report", "$dir/slow-report.json", "--baseline", "$dir/baseline.json")
        assertEquals(output, ExitCode.REGRESSION, code)
        assertTrue(output, output.contains("FAIL"))
    }

    @Test
    fun `thresholds can be relaxed from the command line`() {
        val dir = temp.root
        raw("a.json", 10)
        run("report", "--results", "$dir/a.json", "--out", "$dir/a-report.json")
        run("baseline", "--report", "$dir/a-report.json", "--out", "$dir/baseline.json")
        raw("b.json", 20)
        run("report", "--results", "$dir/b.json", "--out", "$dir/b-report.json")
        val (code, _) = run("compare", "--report", "$dir/b-report.json", "--baseline", "$dir/baseline.json", "--threshold", "p95=2.0", "--threshold=p50=2.0")
        assertEquals(ExitCode.OK, code)
    }

    @Test
    fun `usage errors exit with 2`() {
        assertEquals(ExitCode.USAGE, run().first)
        assertEquals(ExitCode.USAGE, run("explode").first)
        assertEquals(ExitCode.USAGE, run("compare", "--report").first)
        assertEquals(ExitCode.USAGE, run("compare", "--threshold", "p42=1").first)
        assertEquals(ExitCode.OK, run("--help").first)
    }

    @Test
    fun `invalid files exit with 3`() {
        val broken = File(temp.root, "broken.json").apply { writeText("{nope") }
        val good = File(temp.root, "good.json").apply { writeText("""{"schemaVersion":1,"kind":"baseline","metrics":{}}""") }
        assertEquals(ExitCode.INVALID_INPUT, run("compare", "--report", broken.path, "--baseline", good.path).first)
        assertEquals(ExitCode.INVALID_INPUT, run("compare", "--report", "missing.json", "--baseline", good.path).first)
    }
}
