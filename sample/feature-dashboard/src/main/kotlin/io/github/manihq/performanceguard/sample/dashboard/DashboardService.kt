package io.github.manihq.performanceguard.sample.dashboard

import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.customer.CustomerRepository
import io.github.manihq.performanceguard.sample.invoice.InvoiceRepository
import io.github.manihq.performanceguard.sample.invoice.InvoiceTotals
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class Dashboard(val customerCount: Int, val totals: InvoiceTotals)

class DashboardService(
    private val invoices: InvoiceRepository = InvoiceRepository(),
    private val customers: CustomerRepository = CustomerRepository(),
) {
    /** Measures the whole screen load, including the guarded calls it makes in parallel. */
    @PerformanceGuard
    suspend fun loadDashboard(customerId: String): Dashboard = coroutineScope {
        val found = async { customers.search("Customer") }
        val list = async { invoices.loadInvoices(customerId) }
        Dashboard(found.await().size, invoices.calculateTotals(list.await()))
    }
}
