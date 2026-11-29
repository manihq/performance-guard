package io.github.manihq.performanceguard.sample.invoice

import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Invoice(val id: String, val customerId: String, val amountCents: Long, val paid: Boolean)

data class InvoiceTotals(val count: Int, val outstandingCents: Long, val paidCents: Long)

class InvoiceRepository {

    @PerformanceGuard
    suspend fun loadInvoices(customerId: String): List<Invoice> = withContext(Dispatchers.IO) {
        Work.io(20 + Work.injectedSlowdownMs)
        (1..25).map { Invoice("INV-$customerId-$it", customerId, amountCents = it * 1_250L, paid = it % 3 == 0) }
    }

    @PerformanceGuard
    fun calculateTotals(invoices: List<Invoice>): InvoiceTotals {
        Work.io(5)
        val (paid, open) = invoices.partition { it.paid }
        return InvoiceTotals(invoices.size, open.sumOf { it.amountCents }, paid.sumOf { it.amountCents })
    }
}

/** Explicit name: the baseline survives renaming the function or moving the file. */
@PerformanceGuard(name = "invoice.formatAmount")
fun Long.formatAmount(currency: String = "USD"): String {
    Work.io(2)
    return "%s %d.%02d".format(currency, this / 100, this % 100)
}
