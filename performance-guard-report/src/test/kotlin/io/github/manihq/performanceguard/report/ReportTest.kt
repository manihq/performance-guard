package io.github.manihq.performanceguard.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistogramLayoutTest {

    // Same table as LogHistogramTest in performance-guard-runtime.
    @Test
    fun `layout is pinned`() {
        val expected = listOf(
            Triple(0L, 0, 0L), Triple(31L, 31, 31L), Triple(64L, 64, 64L), Triple(1000L, 190, 992L),
            Triple(123_456L, 412, 122_880L), Triple(1_000_000L, 509, 999_424L),
            Triple(16_000_000L, 637, 15_990_784L), Triple(1_000_000_000L, 827, 989_855_744L),
            Triple(Long.MAX_VALUE, 1183, 2_164_663_517_184L),
        )
        for ((value, index, lower) in expected) {
            assertEquals("index of $value", index, Histogram.indexOf(value))
            assertEquals("lower bound of $index", lower, Histogram.lowerBound(index))
        }
    }

    @Test
    fun `quantiles stay within bucket error`() {
        val h = Histogram()
        for (ms in 1..100) h.add(Histogram.indexOf(ms * 1_000_000L), 1)
        val p50 = h.quantile(0.50, 1_000_000, 100_000_000)
        val p99 = h.quantile(0.99, 1_000_000, 100_000_000)
        assertTrue("p50=$p50", p50 in 49_000_000..51_000_000)
        assertTrue("p99=$p99", p99 in 97_500_000..100_000_000)
    }

    @Test
    fun `merge adds counts`() {
        val a = Histogram(mapOf(10 to 2L, 20 to 1L))
        val b = Histogram(mapOf(20 to 4L))
        assertEquals(mapOf(10 to 2L, 20 to 5L), a.merge(b).buckets())
        assertEquals(3, a.total) // inputs unchanged
    }
}

class JsonTest {

    @Test
    fun `round trips nested values`() {
        val value = linkedMapOf(
            "s" to "quote \" slash \\ newline \n tab \t µ",
            "n" to 42L, "neg" to -7L, "d" to 1.5, "b" to true, "nil" to null,
            "list" to listOf(1L, 2L, listOf<Any>()), "obj" to linkedMapOf("x" to emptyMap<String, Any>()),
        )
        assertEquals(value, Json.parse(Json.write(value)))
        assertEquals(value, Json.parse(Json.write(value, indent = false)))
    }

    @Test
    fun `parses escapes and exponents`() {
        assertEquals("Aé", Json.parse("\"\\u0041\\u00e9\""))
        assertEquals(1500.0, Json.parse("1.5e3"))
    }

    @Test(expected = Json.ParseException::class)
    fun `rejects trailing garbage`() {
        Json.parse("{} x")
    }

    @Test(expected = Json.ParseException::class)
    fun `rejects truncated input`() {
        Json.parse("{\"a\": [1, 2")
    }
}

class AggregatorTest {

    @get:Rule val temp = TemporaryFolder()

    private fun rawResults(vararg sites: String, environment: String = "\"runtime\":\"jvm\"") =
        """{"schemaVersion":1,"kind":"raw-results","createdAtMillis":0,"environment":{$environment},
           "internalErrors":0,"droppedEvents":0,"sites":[${sites.joinToString(",")}],"events":[]}"""

    private fun site(id: String, durationsMs: List<Long>, failures: Long = 0, module: String = ":app"): String {
        val h = Histogram()
        durationsMs.forEach { h.add(Histogram.indexOf(it * 1_000_000), 1) }
        val buckets = h.buckets().entries.joinToString(",") { "[${it.key},${it.value}]" }
        return """{"id":"$id","module":"$module","suspend":false,"invocations":${durationsMs.size + failures},
            "sampled":${durationsMs.size + failures},"failures":$failures,"cancelled":0,
            "successSumNanos":${durationsMs.sum() * 1_000_000},"minNanos":${(durationsMs.minOrNull() ?: 0) * 1_000_000},
            "maxNanos":${(durationsMs.maxOrNull() ?: 0) * 1_000_000},"histogram":{"layout":"log32","buckets":[$buckets]}}"""
    }

    private fun manifest(module: String, vararg ids: String) =
        """{"schemaVersion":1,"kind":"manifest","idFormat":1,"module":"$module","functions":[${
            ids.joinToString(",") { """{"id":"$it","displayName":"${it.substringBefore('(')}","module":"$module","suspend":false}""" }
        }]}"""

    private fun file(name: String, text: String) = File(temp.root, name).apply { writeText(text) }

    @Test
    fun `merges results from several processes exactly`() {
        val a = file("a.json", rawResults(site("p#load()", (1L..50L).toList())))
        val b = file("b.json", rawResults(site("p#load()", (51L..100L).toList(), failures = 3)))
        val report = Aggregator.aggregate(emptyList(), listOf(a, b), "build-1")
        val m = report.metrics.single()
        assertEquals(100, m.count)
        assertEquals(103, m.invocations)
        assertEquals(3, m.failures)
        assertEquals(1_000_000, m.minNanos)
        assertEquals(100_000_000, m.maxNanos)
        assertTrue("p50=${m.p50Nanos}", m.p50Nanos in 49_000_000..51_000_000)
        assertTrue(report.errors.isEmpty())
    }

    @Test
    fun `lists declared functions that never ran`() {
        val manifest = file("m.json", manifest(":app", "p#load()", "p#save()"))
        val raw = file("r.json", rawResults(site("p#load()", listOf(5))))
        val report = Aggregator.aggregate(listOf(manifest), listOf(raw), "b")
        assertEquals(listOf("p#save()"), report.notExercised)
    }

    @Test
    fun `duplicate id across modules is an error`() {
        val m1 = file("m1.json", manifest(":a", "x#run()"))
        val m2 = file("m2.json", manifest(":b", "x#run()"))
        val report = Aggregator.aggregate(listOf(m1, m2), emptyList(), "b")
        assertEquals(1, report.errors.size)
        assertTrue(report.errors.single().contains("Duplicate ID"))
    }

    @Test
    fun `corrupt and future files are reported, not fatal`() {
        val good = file("good.json", rawResults(site("p#a()", listOf(1))))
        val broken = file("broken.json", "{not json")
        val future = file("future.json", """{"schemaVersion":99,"kind":"raw-results","sites":[]}""")
        val report = Aggregator.aggregate(emptyList(), listOf(good, broken, future), "b")
        assertEquals(1, report.metrics.size)
        assertEquals(2, report.errors.size)
    }

    @Test
    fun `report and baseline survive a round trip`() {
        val raw = file("r.json", rawResults(site("p#a(kotlin.Int)", (1L..40L).toList())))
        val report = Aggregator.aggregate(emptyList(), listOf(raw), "b")
        val again = Report.parse(report.toJson())
        assertEquals(report.metrics, again.metrics)
        val baseline = Baseline.from(report)
        assertEquals(baseline, Baseline.parse(baseline.toJson()))
    }

    @Test
    fun `short names`() {
        assertEquals("Repo#load", Aggregator.shortName("com.app.Repo#load(kotlin.Int)"))
        assertEquals("parse", Aggregator.shortName("com.app#parse(kotlin.String)"))
        assertEquals("checkout-flow", Aggregator.shortName("checkout-flow"))
    }
}

class ComparatorTest {

    private fun metric(id: String, p50Ms: Long, p95Ms: Long, count: Long = 100) = Metric(
        id = id, displayName = id, module = ":app", isSuspend = false, invocations = count, sampled = count,
        failures = 0, cancelled = 0, count = count, minNanos = 0, maxNanos = p95Ms * 2_000_000, meanNanos = p50Ms * 1_000_000,
        p50Nanos = p50Ms * 1_000_000, p90Nanos = p95Ms * 1_000_000, p95Nanos = p95Ms * 1_000_000, p99Nanos = p95Ms * 1_000_000,
        histogram = Histogram(),
    )

    private fun report(vararg metrics: Metric, env: Map<String, String> = mapOf("runtime" to "jvm"), notExercised: List<String> = emptyList()) =
        Report("b", "", env, metrics.toList(), notExercised, emptyList(), emptyList(), 0, 0)

    private val baseline = Baseline.from(report(metric("a", 100, 200), metric("b", 100, 200), metric("gone", 10, 20)))

    @Test
    fun `pass, warning and fail`() {
        val current = report(metric("a", 103, 205), metric("b", 100, 220), metric("gone", 10, 20))
        val result = Comparator.compare(current, baseline)
        assertEquals(Status.PASS, result.comparisons.first { it.id == "a" }.status)
        assertEquals(Status.WARNING, result.comparisons.first { it.id == "b" }.status) // +10 % on P95, limit 15 %
        assertEquals(Status.WARNING, result.status)

        val slow = report(metric("a", 100, 260), metric("b", 100, 200), metric("gone", 10, 20))
        val failed = Comparator.compare(slow, baseline)
        assertEquals(Status.FAIL, failed.status)
        assertTrue(failed.comparisons.first { it.id == "a" }.reason.startsWith("P95 +30.0%"))
    }

    @Test
    fun `small absolute changes are ignored`() {
        val tiny = Baseline.from(report(metric("fast", 1, 2)))
        val result = Comparator.compare(report(metric("fast", 1, 3)), tiny) // +50 % but only +1 ms
        assertEquals(Status.PASS, result.status)
    }

    @Test
    fun `few samples never fail`() {
        val result = Comparator.compare(report(metric("a", 500, 900, count = 5)), baseline)
        assertEquals(Status.INSUFFICIENT_DATA, result.comparisons.first { it.id == "a" }.status)
        assertFalse(result.failed)
    }

    @Test
    fun `new and removed functions`() {
        val result = Comparator.compare(report(metric("a", 100, 200), metric("fresh", 1, 1), notExercised = listOf("b")), baseline)
        assertEquals(Status.NEW, result.comparisons.first { it.id == "fresh" }.status)
        assertEquals(Status.REMOVED, result.comparisons.first { it.id == "b" }.status)
        assertTrue(result.comparisons.first { it.id == "b" }.reason.contains("not exercised"))
        assertEquals(Status.PASS, result.status)
    }

    @Test
    fun `different environment is not enforced`() {
        val current = report(metric("a", 100, 900), env = mapOf("runtime" to "art"))
        val result = Comparator.compare(current, baseline)
        assertEquals(Status.ENV_MISMATCH, result.status)
        assertFalse(result.failed)
    }

    @Test
    fun `aggregation errors fail the check`() {
        val broken = Report("b", "", emptyMap(), emptyList(), emptyList(), listOf("Duplicate ID"), emptyList(), 0, 0)
        assertEquals(Status.FAIL, Comparator.compare(broken, baseline).status)
    }

    @Test
    fun `text output mentions status`() {
        val text = TextRenderer.renderComparison(Comparator.compare(report(metric("a", 100, 260)), baseline))
        assertTrue(text, text.startsWith("Performance Guard: FAIL"))
        assertTrue(text, text.contains("200.0ms → 260.0ms"))
        assertEquals("1.5ms", TextRenderer.ms(1_500_000))
    }
}
