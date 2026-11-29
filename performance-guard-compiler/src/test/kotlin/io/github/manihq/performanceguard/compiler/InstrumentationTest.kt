package io.github.manihq.performanceguard.compiler

import io.github.manihq.performanceguard.compiler.TestCompiler.Plugin
import io.github.manihq.performanceguard.runtime.PerformanceGuardRuntime
import io.github.manihq.performanceguard.runtime.SiteSnapshot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The central guarantee: instrumented code behaves exactly like the original.
 * Each scenario is compiled with and without the plugin; results must be identical,
 * and the runtime must have recorded the expected calls.
 */
class InstrumentationTest {

    @Before
    fun clear() = PerformanceGuardRuntime.reset()

    private fun site(id: String): SiteSnapshot =
        PerformanceGuardRuntime.snapshot().firstOrNull { it.id == id }
            ?: error("No site '$id'. Registered: ${PerformanceGuardRuntime.snapshot().map { it.id }}")

    /** Compiles [source] twice, runs both, asserts equal results, returns the instrumented result. */
    private fun sameBehaviour(source: String, packageName: String): Any? {
        val plain = TestCompiler.compile(source.replace("package $packageName", "package ${packageName}_plain"), Plugin.NONE)
        assertTrue(plain.messages, plain.ok)
        val instrumented = TestCompiler.compile(source, Plugin.ENABLED)
        assertTrue(instrumented.messages, instrumented.ok)
        val expected = plain.run("${packageName}_plain.Scenario")
        val actual = instrumented.run("$packageName.Scenario")
        assertEquals(expected, actual)
        return actual
    }

    @Test
    fun `return values of every kind are preserved`() {
        val result = sameBehaviour(
            """
            package returns
            import io.github.manihq.performanceguard.PerformanceGuard

            class Values {
                @PerformanceGuard fun int(): Int = 42
                @PerformanceGuard fun string(): String { return "hello" }
                @PerformanceGuard fun nullable(flag: Boolean): String? = if (flag) null else "x"
                @PerformanceGuard fun <T> generic(value: T): T = value
                @PerformanceGuard fun result(ok: Boolean): Result<Int> = if (ok) Result.success(1) else Result.failure(RuntimeException("no"))
                @PerformanceGuard fun list(): List<Int> = listOf(1, 2)
                @PerformanceGuard fun unit(sink: MutableList<String>) { sink.add("u") }
                @PerformanceGuard fun char(): Char = 'c'
                @PerformanceGuard fun double(): Double = 1.5
            }

            object Scenario {
                fun run(): String {
                    val v = Values()
                    val sink = mutableListOf<String>()
                    v.unit(sink)
                    return listOf(v.int(), v.string(), v.nullable(true), v.nullable(false), v.generic("g"),
                        v.result(true).getOrNull(), v.result(false).exceptionOrNull()?.message, v.list(), sink, v.char(), v.double()).toString()
                }
            }
            """.trimIndent(),
            "returns",
        )
        assertEquals("[42, hello, null, x, g, 1, no, [1, 2], [u], c, 1.5]", result)
        assertEquals(1, site("returns.Values#int()").sampled)
        assertEquals(2, site("returns.Values#nullable(kotlin.Boolean)").sampled)
        assertEquals(1, site("returns.Values#generic(kotlin.Any)").sampled)
    }

    @Test
    fun `every return path is measured exactly once`() {
        sameBehaviour(
            """
            package paths
            import io.github.manihq.performanceguard.PerformanceGuard

            class Paths {
                @PerformanceGuard
                fun pick(n: Int): String {
                    if (n == 0) return "zero"
                    for (i in 1..10) { if (i == n) return "loop" }
                    when (n) { 42 -> return "answer" }
                    try { if (n < 0) return "negative" } finally { }
                    return "other"
                }
            }

            object Scenario {
                fun run(): String = listOf(0, 3, 42, -1, 100).map { Paths().pick(it) }.toString()
            }
            """.trimIndent(),
            "paths",
        )
        val s = site("paths.Paths#pick(kotlin.Int)")
        assertEquals(5, s.invocations)
        assertEquals(5, s.sampled)
        assertEquals(0, s.failures)
    }

    @Test
    fun `exceptions keep their identity and are recorded as failures`() {
        val result = sameBehaviour(
            """
            package errors
            import io.github.manihq.performanceguard.PerformanceGuard

            val shared = IllegalStateException("same instance")

            class Thrower {
                @PerformanceGuard fun fail(): Int = throw shared
                @PerformanceGuard fun never(): Nothing = throw UnsupportedOperationException("nothing")
                @PerformanceGuard fun caughtInside(): String = try { error("inner") } catch (e: IllegalStateException) { "caught" }
                @PerformanceGuard fun rethrowInFinally(log: MutableList<String>): Int {
                    try { throw RuntimeException("x") } finally { log.add("finally ran") }
                }
            }

            object Scenario {
                fun run(): String {
                    val t = Thrower()
                    val log = mutableListOf<String>()
                    val same = try { t.fail(); false } catch (e: IllegalStateException) { e === shared }
                    val nothing = try { t.never() } catch (e: UnsupportedOperationException) { e.message }
                    val inner = t.caughtInside()
                    val fin = try { t.rethrowInFinally(log); "no" } catch (e: RuntimeException) { e.message }
                    return listOf(same, nothing, inner, fin, log).toString()
                }
            }
            """.trimIndent(),
            "errors",
        )
        assertEquals("[true, nothing, caught, x, [finally ran]]", result)
        assertEquals(1, site("errors.Thrower#fail()").failures)
        assertEquals(1, site("errors.Thrower#never()").failures)
        assertEquals(0, site("errors.Thrower#caughtInside()").failures)
        assertEquals(1, site("errors.Thrower#rethrowInFinally(kotlin.collections.MutableList)").failures)
    }

    @Test
    fun `default arguments, overloads, extensions and explicit names`() {
        sameBehaviour(
            """
            package shapes
            import io.github.manihq.performanceguard.PerformanceGuard

            class Shapes {
                @PerformanceGuard fun area(w: Int, h: Int = 2): Int = w * h
                @PerformanceGuard fun area(r: Double): Double = 3.0 * r * r
                companion object { @PerformanceGuard fun create(): Shapes = Shapes() }
            }

            @PerformanceGuard fun String.shout(times: Int = 1): String = uppercase().repeat(times)
            @PerformanceGuard(name = "shapes.fixed") fun fixed(vararg values: Int): Int = values.sum()

            object Scenario {
                fun run(): String {
                    val s = Shapes.create()
                    return listOf(s.area(3), s.area(3, 3), s.area(1.0), "a".shout(), "b".shout(2), fixed(1, 2, 3)).toString()
                }
            }
            """.trimIndent(),
            "shapes",
        )
        assertEquals(2, site("shapes.Shapes#area(kotlin.Int,kotlin.Int)").sampled) // default args measured once per call
        assertEquals(1, site("shapes.Shapes#area(kotlin.Double)").sampled)
        assertEquals(1, site("shapes.Shapes.Companion#create()").sampled)
        assertEquals(2, site("shapes#kotlin.String.shout(kotlin.Int)").sampled)
        assertEquals(1, site("shapes.fixed").sampled)
    }

    @Test
    fun `suspend functions keep coroutine behaviour`() {
        val result = sameBehaviour(
            """
            package coroutines
            import io.github.manihq.performanceguard.PerformanceGuard
            import kotlinx.coroutines.*

            class Loader {
                @PerformanceGuard suspend fun immediate(): Int = 1
                @PerformanceGuard suspend fun delayed(): String { delay(20); return "done" }
                @PerformanceGuard suspend fun hop(): String {
                    withContext(Dispatchers.Default) { delay(5) }
                    delay(5)
                    return "hopped"
                }
                @PerformanceGuard suspend fun failLater(): Int { delay(5); throw IllegalArgumentException("late") }
                @PerformanceGuard suspend fun forever(): Int { delay(60_000); return 0 }
                @PerformanceGuard suspend fun tail(): String = delayed()
            }

            object Scenario {
                fun run(): String = runBlocking {
                    val l = Loader()
                    val late = runCatching { l.failLater() }.exceptionOrNull()?.message
                    val job = launch { l.forever() }
                    delay(20)
                    job.cancelAndJoin()
                    val timedOut = withTimeoutOrNull(20) { l.forever() }
                    listOf(l.immediate(), l.delayed(), l.hop(), late, job.isCancelled, timedOut, l.tail()).toString()
                }
            }
            """.trimIndent(),
            "coroutines",
        )
        assertEquals("[1, done, hopped, late, true, null, done]", result)
        val delayed = site("coroutines.Loader#delayed()")
        assertEquals(2, delayed.sampled) // direct call + via tail()
        assertTrue("delay(20) should take >= 20ms, min was ${delayed.minNanos}", delayed.minNanos >= 20_000_000)
        assertEquals(1, site("coroutines.Loader#failLater()").failures)
        val forever = site("coroutines.Loader#forever()")
        assertEquals(2, forever.cancelled)
        assertEquals(0, forever.failures)
        assertTrue(site("coroutines.Loader#hop()").isSuspend)
    }

    @Test
    fun `sampling option is applied`() {
        val r = TestCompiler.compile(
            """
            package sampling
            import io.github.manihq.performanceguard.PerformanceGuard
            object Scenario {
                @PerformanceGuard fun tick(): Int = 1
                fun run(): Int = (1..100).sumOf { tick() }
            }
            """.trimIndent(),
            Plugin.ENABLED,
            "samplingRate=0.1",
        )
        assertTrue(r.messages, r.ok)
        assertEquals(100, r.run("sampling.Scenario"))
        val s = site("sampling.Scenario#tick()")
        assertEquals(100, s.invocations)
        assertEquals(10, s.sampled)
    }

    @Test
    fun `disabled plugin produces identical bytecode`() {
        val source = """
            package same
            import io.github.manihq.performanceguard.PerformanceGuard
            class C { @PerformanceGuard fun f(x: Int): Int = x + 1 }
        """.trimIndent()
        val none = TestCompiler.compile(source, Plugin.NONE)
        val disabled = TestCompiler.compile(source, Plugin.DISABLED)
        assertTrue(none.ok && disabled.ok)
        val a = none.classes()
        val b = disabled.classes()
        assertEquals(a.keys, b.keys)
        a.forEach { (name, bytes) -> assertArrayEquals(name, bytes, b.getValue(name)) }
    }

    @Test
    fun `unsupported declarations fail with a clear message`() {
        val cases = mapOf(
            "inline" to "class A { @PerformanceGuard inline fun f(): Int = 1 }",
            "local" to "fun outer(): Int {\n    @PerformanceGuard fun inner(): Int = 1\n    return inner()\n}",
            "abstract" to "abstract class A { @PerformanceGuard abstract fun f(): Int }",
        )
        for ((name, code) in cases) {
            val r = TestCompiler.compile("package bad\nimport io.github.manihq.performanceguard.PerformanceGuard\n$code", Plugin.ENABLED)
            assertFalse("$name should not compile", r.ok)
            assertTrue("$name: ${r.messages}", r.messages.contains("@PerformanceGuard can't be used on"))
        }
    }
}
