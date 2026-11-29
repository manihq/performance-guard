package io.github.manihq.performanceguard.report

/**
 * Sparse, mergeable copy of the runtime's "log32" latency histogram.
 *
 * Merging histograms (adding bucket counts) is exact, which is why results from many
 * processes, test tasks and modules can be combined; percentiles themselves can't be
 * averaged. The bucket formulas must match `LogHistogram` in the runtime exactly —
 * `HistogramLayoutTest` pins both to the same values.
 */
public class Histogram(buckets: Map<Int, Long> = emptyMap()) {

    private val counts = sortedMapOf<Int, Long>().apply { putAll(buckets.filterValues { it > 0 }) }

    public val total: Long get() = counts.values.sum()

    public fun buckets(): Map<Int, Long> = counts.toMap()

    public fun add(index: Int, count: Long) {
        if (count > 0) counts.merge(index, count, Long::plus)
    }

    override fun equals(other: Any?): Boolean = other is Histogram && other.counts == counts
    override fun hashCode(): Int = counts.hashCode()
    override fun toString(): String = "Histogram(total=$total, buckets=${counts.size})"

    public fun merge(other: Histogram): Histogram = Histogram(counts).also { merged ->
        other.counts.forEach { (i, c) -> merged.add(i, c) }
    }

    /**
     * Value at quantile [q] (0..1): the midpoint of the bucket holding the ceil(q·n)-th
     * smallest sample, clamped to the observed [min, max]. Relative error ≤ ~1.6 %.
     */
    public fun quantile(q: Double, min: Long, max: Long): Long {
        val n = total
        if (n == 0L) return 0
        val rank = kotlin.math.ceil(q.coerceIn(0.0, 1.0) * n).toLong().coerceAtLeast(1)
        var seen = 0L
        for ((index, count) in counts) {
            seen += count
            if (seen >= rank) {
                val mid = lowerBound(index) + width(index) / 2
                return mid.coerceIn(min.coerceAtMost(max), max)
            }
        }
        return max
    }

    public companion object {
        public const val LAYOUT: String = "log32"
        private const val SUB_BITS = 5
        private const val SUB_COUNT = 1 shl SUB_BITS
        public const val MAX_VALUE: Long = (1L shl 41) - 1

        public fun lowerBound(index: Int): Long {
            if (index < SUB_COUNT) return index.toLong()
            val exponent = (index - SUB_COUNT) / SUB_COUNT + SUB_BITS
            val sub = (index - SUB_COUNT) % SUB_COUNT
            return (SUB_COUNT + sub).toLong() shl (exponent - SUB_BITS)
        }

        public fun width(index: Int): Long {
            if (index < SUB_COUNT) return 1
            val exponent = (index - SUB_COUNT) / SUB_COUNT + SUB_BITS
            return 1L shl (exponent - SUB_BITS)
        }

        public fun indexOf(value: Long): Int {
            val v = value.coerceIn(0, MAX_VALUE)
            if (v < SUB_COUNT) return v.toInt()
            val exponent = 63 - java.lang.Long.numberOfLeadingZeros(v)
            val sub = ((v ushr (exponent - SUB_BITS)) and (SUB_COUNT - 1).toLong()).toInt()
            return SUB_COUNT + (exponent - SUB_BITS) * SUB_COUNT + sub
        }
    }
}
