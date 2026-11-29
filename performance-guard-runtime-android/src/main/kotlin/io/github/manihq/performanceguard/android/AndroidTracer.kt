package io.github.manihq.performanceguard.android

import android.os.Build
import android.os.Trace
import io.github.manihq.performanceguard.runtime.Site
import io.github.manihq.performanceguard.runtime.Tracer

/**
 * Emits Perfetto/systrace sections for guarded functions when tracing is enabled in the
 * Gradle DSL. Regular functions use synchronous sections. Suspend functions may resume on
 * another thread, so they use async sections (API 29+), keyed by their start time.
 */
internal object AndroidTracer : Tracer {

    override fun begin(site: Site, startNanos: Long) {
        try {
            if (site.isSuspend) {
                if (Build.VERSION.SDK_INT >= 29) Trace.beginAsyncSection(site.traceName, cookie(site, startNanos))
            } else {
                Trace.beginSection(site.traceName)
            }
        } catch (t: Throwable) {
            // tracing must never affect the app
        }
    }

    override fun end(site: Site, startNanos: Long) {
        try {
            if (site.isSuspend) {
                if (Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection(site.traceName, cookie(site, startNanos))
            } else {
                Trace.endSection()
            }
        } catch (t: Throwable) {
        }
    }

    private fun cookie(site: Site, startNanos: Long): Int = (startNanos xor site.id.hashCode().toLong()).toInt()
}
