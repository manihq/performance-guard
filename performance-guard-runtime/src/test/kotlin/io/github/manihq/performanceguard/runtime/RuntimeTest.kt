package io.github.manihq.performanceguard.runtime

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class RuntimeTest {

    private var counter = 0
    private fun uniqueId(name: String) = "test.Runtime#$name${counter++}()"

    @After
    fun tearDown() {
        PerformanceGuardRuntime.enabled = true
    }

    @Test
    fun `measures a call`() {
        val site = PerformanceGuardRuntime.site(uniqueId("measure"), ":test", 0, 1.0, 0)
        val t = site.enter()
        Thread.sleep(2)
        site.exit(t, Outcome.SUCCESS)

        assertEquals(1, site.sampled.sum())
        assertTrue("min should be at least 2ms, was ${site.min.get()}", site.min.get() >= 2_000_000)
        assertEquals(site.min.get(), site.max.get())
    }

    @Test
    fun `counts failures and cancellations separately and keeps them out of latency`() {
        val site = PerformanceGuardRuntime.site(uniqueId("outcomes"), ":test", 0, 1.0, 0)
        site.exit(site.enter(), Outcome.SUCCESS)
        site.exit(site.enter(), PerformanceGuardRuntime.classify(IllegalStateException()))
        site.exit(site.enter(), PerformanceGuardRuntime.classify(CancellationException()))

        assertEquals(3, site.sampled.sum())
        assertEquals(1, site.failures.sum())
        assertEquals(1, site.cancelled.sum())
        assertEquals(1, site.histogramSnapshot().sumOf { it[1] })
    }

    @Test
    fun `same id returns the same site`() {
        val id = uniqueId("same")
        assertTrue(PerformanceGuardRuntime.site(id, ":a", 0, 1.0, 0) === PerformanceGuardRuntime.site(id, ":a", 0, 1.0, 0))
    }

    @Test
    fun `concurrent recording loses nothing`() {
        val site = PerformanceGuardRuntime.site(uniqueId("concurrent"), ":test", 0, 1.0, 0)
        val threads = 8
        val perThread = 20_000
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        repeat(threads) {
            pool.execute {
                start.await()
                repeat(perThread) { site.exit(site.enter(), Outcome.SUCCESS) }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))

        val total = threads * perThread.toLong()
        assertEquals(total, site.invocations.sum())
        assertEquals(total, site.sampled.sum())
        assertEquals(total, site.histogramSnapshot().sumOf { it[1] })
    }

    @Test
    fun `counter sampling takes exactly every nth call`() {
        val site = PerformanceGuardRuntime.site(uniqueId("sample10"), ":test", 0, 0.1, 0)
        repeat(1000) { site.exit(site.enter(), Outcome.SUCCESS) }
        assertEquals(1000, site.invocations.sum())
        assertEquals(100, site.sampled.sum())
    }

    @Test
    fun `random sampling is roughly right`() {
        val site = PerformanceGuardRuntime.site(uniqueId("sample30"), ":test", 0, 0.3, 0)
        repeat(20_000) { site.exit(site.enter(), Outcome.SUCCESS) }
        val ratio = site.sampled.sum() / 20_000.0
        assertTrue("ratio was $ratio", ratio in 0.27..0.33)
    }

    @Test
    fun `rate zero measures nothing`() {
        val site = PerformanceGuardRuntime.site(uniqueId("sample0"), ":test", 0, 0.0, 0)
        repeat(100) { assertEquals(0L, site.enter()) }
        assertEquals(0, site.sampled.sum())
    }

    @Test
    fun `disabled runtime does not measure`() {
        val site = PerformanceGuardRuntime.site(uniqueId("disabled"), ":test", 0, 1.0, 0)
        PerformanceGuardRuntime.enabled = false
        val t = site.enter()
        site.exit(t, Outcome.SUCCESS)
        assertEquals(0L, t)
        assertEquals(0, site.invocations.sum())
        assertEquals(0, site.sampled.sum())
    }

    @Test
    fun `exit with an unmeasured token does nothing`() {
        val site = PerformanceGuardRuntime.site(uniqueId("token"), ":test", 0, 1.0, 0)
        site.exit(0L, Outcome.SUCCESS)
        assertEquals(0, site.sampled.sum())
    }

    @Test
    fun `reset clears counters in place`() {
        val site = PerformanceGuardRuntime.site(uniqueId("reset"), ":test", 0, 1.0, 0)
        site.exit(site.enter(), Outcome.SUCCESS)
        PerformanceGuardRuntime.reset()
        assertEquals(0, site.sampled.sum())
        assertTrue(site.histogramSnapshot().isEmpty())
        site.exit(site.enter(), Outcome.SUCCESS)
        assertEquals(1, site.sampled.sum())
    }

    @Test
    fun `flush writes a raw results file`() {
        val dir = createTempDir()
        val previous = PerformanceGuardRuntime.outputDirectory
        try {
            PerformanceGuardRuntime.outputDirectory = dir
            val site = PerformanceGuardRuntime.site(uniqueId("flush"), ":test", Site.Flags.SUSPEND, 1.0, 0)
            site.exit(site.enter(), Outcome.SUCCESS)

            val file = PerformanceGuardRuntime.flush()

            assertNotNull(file)
            val json = file!!.readText()
            assertTrue(json.startsWith("{\"schemaVersion\":1,\"kind\":\"raw-results\""))
            assertTrue(json.contains(site.id))
            assertTrue(json.contains("\"suspend\":true"))
            assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
        } finally {
            PerformanceGuardRuntime.outputDirectory = previous
            dir.deleteRecursively()
        }
    }

    @Test
    fun `flush without a directory returns null`() {
        val previous = PerformanceGuardRuntime.outputDirectory
        PerformanceGuardRuntime.outputDirectory = null
        try {
            assertNull(PerformanceGuardRuntime.flush())
        } finally {
            PerformanceGuardRuntime.outputDirectory = previous
        }
    }

    @Test
    fun `flush to an unwritable location fails quietly`() {
        val previous = PerformanceGuardRuntime.outputDirectory
        val blocker = File.createTempFile("pguard", "file") // a file, not a directory
        try {
            PerformanceGuardRuntime.site(uniqueId("unwritable"), ":test", 0, 1.0, 0)
            PerformanceGuardRuntime.outputDirectory = File(blocker, "sub")
            val errorsBefore = PerformanceGuardRuntime.internalErrorCount
            assertNull(PerformanceGuardRuntime.flush())
            assertTrue(PerformanceGuardRuntime.internalErrorCount > errorsBefore)
        } finally {
            PerformanceGuardRuntime.outputDirectory = previous
            blocker.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun createTempDir(): File = kotlin.io.createTempDir("pg-test")
}

class LogHistogramTest {

    // Same table as HistogramLayoutTest in performance-guard-report. If you change the
    // layout, change both and bump the layout name, or old reports will merge incorrectly.
    @Test
    fun `layout is pinned`() {
        val expected = listOf(
            Triple(0L, 0, 0L), Triple(31L, 31, 31L), Triple(64L, 64, 64L), Triple(1000L, 190, 992L),
            Triple(123_456L, 412, 122_880L), Triple(1_000_000L, 509, 999_424L),
            Triple(16_000_000L, 637, 15_990_784L), Triple(1_000_000_000L, 827, 989_855_744L),
            Triple(Long.MAX_VALUE, 1183, 2_164_663_517_184L),
        )
        for ((value, index, lower) in expected) {
            assertEquals("index of $value", index, LogHistogram.indexOf(value))
            assertEquals("lower bound of $index", lower, LogHistogram.lowerBound(index))
        }
    }

    @Test
    fun `small values get exact buckets`() {
        for (v in 0L until 32L) {
            val i = LogHistogram.indexOf(v)
            assertEquals(v, LogHistogram.lowerBound(i))
            assertEquals(1, LogHistogram.width(i))
        }
    }

    @Test
    fun `every value falls inside its bucket`() {
        val random = Random(42)
        repeat(100_000) {
            val v = random.nextLong(0, LogHistogram.MAX_VALUE)
            val i = LogHistogram.indexOf(v)
            val lo = LogHistogram.lowerBound(i)
            assertTrue("$v not in bucket $i [$lo, ${lo + LogHistogram.width(i)})", v >= lo && v < lo + LogHistogram.width(i))
        }
    }

    @Test
    fun `midpoint error stays within 1_6 percent`() {
        val random = Random(7)
        repeat(100_000) {
            val v = random.nextLong(1_000, 10_000_000_000)
            val i = LogHistogram.indexOf(v)
            val mid = LogHistogram.lowerBound(i) + LogHistogram.width(i) / 2.0
            val error = kotlin.math.abs(mid - v) / v
            assertTrue("error $error for $v", error <= 1.0 / 64 + 1e-9)
        }
    }

    @Test
    fun `buckets are contiguous and cover the range`() {
        for (i in 0 until LogHistogram.BUCKET_COUNT - 1) {
            assertEquals(LogHistogram.lowerBound(i) + LogHistogram.width(i), LogHistogram.lowerBound(i + 1))
        }
        assertEquals(LogHistogram.BUCKET_COUNT - 1, LogHistogram.indexOf(Long.MAX_VALUE))
    }
}

class EventBufferTest {

    private val site = PerformanceGuardRuntime.site("test.Buffer#f()", ":test", 0, 1.0, 0)

    @Test
    fun `drop newest keeps the first events`() {
        val buffer = EventBuffer(3, EventBuffer.Overflow.DROP_NEWEST)
        (1L..5L).forEach { buffer.offer(site, it, Outcome.SUCCESS) }
        assertEquals(listOf(1L, 2L, 3L), buffer.drain().map { it.durationNanos })
        assertEquals(2, buffer.dropped)
    }

    @Test
    fun `drop oldest keeps the latest events`() {
        val buffer = EventBuffer(3, EventBuffer.Overflow.DROP_OLDEST)
        (1L..5L).forEach { buffer.offer(site, it, Outcome.SUCCESS) }
        assertEquals(listOf(3L, 4L, 5L), buffer.drain().map { it.durationNanos })
        assertEquals(2, buffer.dropped)
    }

    @Test
    fun `drain empties the buffer`() {
        val buffer = EventBuffer(2, EventBuffer.Overflow.DROP_NEWEST)
        buffer.offer(site, 1, Outcome.FAILURE)
        assertEquals(1, buffer.drain().size)
        assertTrue(buffer.drain().isEmpty())
    }
}
