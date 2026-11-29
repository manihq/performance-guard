package io.github.manihq.performanceguard.runtime

import java.util.concurrent.atomic.AtomicLongArray

/**
 * Lock-free, fixed-size latency histogram.
 *
 * Layout ("log32"): values below 32 ns get one bucket each; above that, every power of
 * two is split into 32 equal sub-buckets. Reporting the bucket midpoint keeps the
 * relative error within ±1/64 (about 1.6 %). Values are clamped to [MAX_VALUE] (~36 min).
 *
 * The same layout is implemented in `performance-guard-report` (which must not depend
 * on the runtime); a test there pins both to identical bucket boundaries.
 */
internal class LogHistogram {
    private val counts = AtomicLongArray(BUCKET_COUNT)

    fun record(valueNanos: Long) {
        counts.incrementAndGet(indexOf(valueNanos))
    }

    /** Non-zero buckets as `index → count`. A concurrent snapshot; good enough for reporting. */
    fun snapshot(): List<LongArray> {
        val out = ArrayList<LongArray>()
        for (i in 0 until BUCKET_COUNT) {
            val c = counts.get(i)
            if (c != 0L) out.add(longArrayOf(i.toLong(), c))
        }
        return out
    }

    companion object {
        const val LAYOUT = "log32"
        private const val SUB_BITS = 5
        private const val SUB_COUNT = 1 shl SUB_BITS // 32
        private const val MAX_EXPONENT = 40
        const val MAX_VALUE: Long = (1L shl (MAX_EXPONENT + 1)) - 1
        const val BUCKET_COUNT: Int = SUB_COUNT + (MAX_EXPONENT - SUB_BITS + 1) * SUB_COUNT

        fun indexOf(valueNanos: Long): Int {
            val v = valueNanos.coerceIn(0, MAX_VALUE)
            if (v < SUB_COUNT) return v.toInt()
            val exponent = 63 - java.lang.Long.numberOfLeadingZeros(v)
            val sub = ((v ushr (exponent - SUB_BITS)) and (SUB_COUNT - 1).toLong()).toInt()
            return SUB_COUNT + (exponent - SUB_BITS) * SUB_COUNT + sub
        }

        fun lowerBound(index: Int): Long {
            if (index < SUB_COUNT) return index.toLong()
            val exponent = (index - SUB_COUNT) / SUB_COUNT + SUB_BITS
            val sub = (index - SUB_COUNT) % SUB_COUNT
            return (SUB_COUNT + sub).toLong() shl (exponent - SUB_BITS)
        }

        fun width(index: Int): Long {
            if (index < SUB_COUNT) return 1
            val exponent = (index - SUB_COUNT) / SUB_COUNT + SUB_BITS
            return 1L shl (exponent - SUB_BITS)
        }
    }
}
