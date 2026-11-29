package io.github.manihq.performanceguard.sample.dashboard

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardPerformanceTest {
    @Test
    fun loadsDashboard() = runBlocking {
        val service = DashboardService()
        repeat(35) { assertEquals(25, service.loadDashboard("C1").totals.count) }
    }
}
