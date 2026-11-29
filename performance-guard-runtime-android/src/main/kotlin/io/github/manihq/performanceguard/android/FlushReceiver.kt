package io.github.manihq.performanceguard.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.manihq.performanceguard.runtime.PerformanceGuardRuntime

/**
 * `adb shell am broadcast -a io.github.manihq.performanceguard.FLUSH -p <package>`
 *
 * Writes the current results so a test harness can pull them before the process is killed
 * (Macrobenchmark runs the app in a separate process that may never get a shutdown callback).
 * The only effect is writing a file in the app's own media directory.
 */
public class FlushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FLUSH) return
        val pending = goAsync()
        Thread({
            try {
                PerformanceGuardRuntime.flush()
            } finally {
                pending.finish()
            }
        }, "performance-guard-flush").start()
    }

    public companion object {
        public const val ACTION_FLUSH: String = "io.github.manihq.performanceguard.FLUSH"
    }
}
