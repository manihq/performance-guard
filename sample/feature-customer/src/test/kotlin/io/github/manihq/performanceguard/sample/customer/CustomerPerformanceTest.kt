package io.github.manihq.performanceguard.sample.customer

import org.junit.Assert.assertTrue
import org.junit.Test

class CustomerPerformanceTest {
    @Test
    fun searchFindsCustomers() {
        val repository = CustomerRepository()
        repeat(40) { assertTrue(repository.search("Customer 1").isNotEmpty()) }
    }
}
