package io.github.manihq.performanceguard.android

import android.content.ComponentCallbacks2
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.database.Cursor
import android.net.Uri
import android.os.Build
import io.github.manihq.performanceguard.runtime.PerformanceGuardRuntime
import java.io.File

/**
 * Sets up the runtime when the app process starts. Apps don't call anything: adding the
 * dependency (which the Gradle plugin does for instrumented variants) is enough.
 *
 * - Results go to `Android/media/<package>/performance-guard/` on shared storage, which
 *   `adb pull` can read without root and the app can write without permissions.
 * - Results are flushed every 10 seconds (only if something changed), when the app goes
 *   to the background, and on the FLUSH broadcast.
 */
public class PerformanceGuardInitializer : ContentProvider() {

    override fun onCreate(): Boolean {
        val context = context?.applicationContext ?: return true
        try {
            PerformanceGuard.install(context)
        } catch (t: Throwable) {
            // Never break app start-up because of a measurement tool.
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

/** Android setup, also callable directly (e.g. from an instrumentation test runner). */
public object PerformanceGuard {

    private const val FLUSH_INTERVAL_MS = 10_000L

    @Volatile
    private var installed = false

    /** Configures output location, device details, tracing and automatic flushing. Idempotent. */
    @JvmStatic
    public fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val app = context.applicationContext
        PerformanceGuardRuntime.outputDirectory = outputDirectory(app)
        PerformanceGuardRuntime.putEnvironment("runtime", "art")
        PerformanceGuardRuntime.putEnvironment("vm", "Android ${Build.VERSION.RELEASE}")
        PerformanceGuardRuntime.putEnvironment("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
        PerformanceGuardRuntime.putEnvironment("sdkInt", Build.VERSION.SDK_INT.toString())
        PerformanceGuardRuntime.putEnvironment("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
        PerformanceGuardRuntime.putEnvironment("arch", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
        val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        PerformanceGuardRuntime.putEnvironment("debuggable", debuggable.toString())
        PerformanceGuardRuntime.putEnvironment("emulator", isEmulator().toString())
        PerformanceGuardRuntime.setTracer(AndroidTracer)

        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) flushAsync()
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = flushAsync()
        })
        startPeriodicFlush()
    }

    /** Writes results now, on a background thread. */
    @JvmStatic
    public fun flushAsync() {
        Thread({ PerformanceGuardRuntime.flush() }, "performance-guard-flush").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun outputDirectory(context: Context): File {
        @Suppress("DEPRECATION")
        val media = context.externalMediaDirs.firstOrNull { it != null }
        val base = media ?: context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "performance-guard")
    }

    private fun startPeriodicFlush() {
        Thread({
            var lastSignature = 0L
            while (true) {
                try {
                    Thread.sleep(FLUSH_INTERVAL_MS)
                    val signature = PerformanceGuardRuntime.snapshot().sumOf { it.sampled }
                    if (signature != lastSignature) {
                        lastSignature = signature
                        PerformanceGuardRuntime.flush()
                    }
                } catch (e: InterruptedException) {
                    return@Thread
                } catch (t: Throwable) {
                    // keep going; the runtime counts its own errors
                }
            }
        }, "performance-guard-periodic-flush").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun isEmulator(): Boolean =
        Build.FINGERPRINT.startsWith("generic") || Build.FINGERPRINT.contains("emulator") ||
            Build.MODEL.contains("Emulator") || Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")
}
