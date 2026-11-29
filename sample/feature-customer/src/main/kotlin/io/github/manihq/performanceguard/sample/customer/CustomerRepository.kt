package io.github.manihq.performanceguard.sample.customer

import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.Work

data class Customer(val id: String, val name: String)

class CustomerRepository {
    private val customers = (1..500).map { Customer("C$it", "Customer $it") }

    @PerformanceGuard
    fun search(query: String): List<Customer> {
        Work.io(10)
        return customers.filter { it.name.contains(query, ignoreCase = true) }
    }

    /** Guarded but never called by a test: shows up as "not exercised" in the report. */
    @PerformanceGuard
    fun exportAll(): String = customers.joinToString("\n") { "${it.id},${it.name}" }
}
