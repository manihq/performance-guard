package io.github.manihq.performanceguard.runtime

/**
 * Optional bounded buffer of raw measurements, for tools that want individual samples
 * rather than histograms. Off unless a capacity is configured.
 *
 * Fixed capacity, preallocated primitive arrays, never grows. When full:
 * - [Overflow.DROP_NEWEST] (default): the new event is discarded — cheapest, keeps the earliest data;
 * - [Overflow.DROP_OLDEST]: the oldest event is overwritten — keeps the latest data.
 * Dropped events are counted and exported, so reports show when data is incomplete.
 *
 * A plain lock is used: the buffer is opt-in, and the critical section is a few array writes.
 */
internal class EventBuffer(val capacity: Int, private val overflow: Overflow) {

    enum class Overflow { DROP_NEWEST, DROP_OLDEST }

    private val sites = arrayOfNulls<Site>(capacity)
    private val durations = LongArray(capacity)
    private val outcomes = ByteArray(capacity)
    private var head = 0 // index of the oldest event
    private var size = 0

    @Volatile
    var dropped: Long = 0
        private set

    fun offer(site: Site, durationNanos: Long, outcome: Int) {
        synchronized(this) {
            if (size == capacity) {
                dropped++
                if (overflow == Overflow.DROP_NEWEST) return
                head = (head + 1) % capacity
                size--
            }
            val slot = (head + size) % capacity
            sites[slot] = site
            durations[slot] = durationNanos
            outcomes[slot] = outcome.toByte()
            size++
        }
    }

    /** Removes and returns all buffered events, oldest first. */
    fun drain(): List<Event> = synchronized(this) {
        val out = ArrayList<Event>(size)
        for (i in 0 until size) {
            val slot = (head + i) % capacity
            out.add(Event(sites[slot]!!.id, durations[slot], outcomes[slot].toInt()))
            sites[slot] = null // don't keep references longer than needed
        }
        head = 0
        size = 0
        out
    }

    data class Event(val id: String, val durationNanos: Long, val outcome: Int)
}
