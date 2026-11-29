package io.github.manihq.performanceguard.sample

/**
 * Stands in for real I/O (network, database) so the sample has stable, known timings.
 * CI sets `sample.slowdownMs` to simulate a regression.
 */
object Work {
    fun io(millis: Long) {
        Thread.sleep(millis)
    }

    val injectedSlowdownMs: Long
        get() = System.getProperty("sample.slowdownMs")?.toLongOrNull() ?: 0
}
