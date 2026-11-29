package io.github.manihq.performanceguard.sample.invoice

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ordinary tests. With -PperformanceGuard=true they also produce timings for every
 * @PerformanceGuard function they call; nothing performance-specific is needed here.
 */
class InvoicePerformanceTest {

    private val repository = InvoiceRepository()

    @Test
    fun loadsAndTotalsInvoices() = runBlocking {
        repeat(40) {
            val invoices = repository.loadInvoices("C$it")
            val totals = repository.calculateTotals(invoices)
            assertEquals(25, totals.count)
        }
    }

    @Test
    fun formatsAmounts() {
        repeat(40) { assertEquals("USD 12.50", 1_250L.formatAmount()) }
    }
}
