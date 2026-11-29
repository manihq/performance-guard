package io.github.manihq.performanceguard.sample.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.dashboard.Dashboard
import io.github.manihq.performanceguard.sample.dashboard.DashboardService
import io.github.manihq.performanceguard.sample.invoice.formatAmount
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val dashboards = DashboardService()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    DashboardScreen(load = ::refresh)
                }
            }
        }
    }

    /** Guarded in the app module too: the debug build measures it on the device. */
    @PerformanceGuard
    suspend fun refresh(): Dashboard = dashboards.loadDashboard("C1")
}

@Composable
private fun DashboardScreen(load: suspend () -> Dashboard) {
    val scope = rememberCoroutineScope()
    var dashboard by remember { mutableStateOf<Dashboard?>(null) }
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Performance Guard sample", style = MaterialTheme.typography.headlineSmall)
        val current = dashboard
        if (current == null) {
            Text("Tap refresh to load the dashboard.")
        } else {
            Text("Customers: ${current.customerCount}")
            Text("Invoices: ${current.totals.count}")
            Text("Outstanding: ${current.totals.outstandingCents.formatAmount()}")
        }
        Button(onClick = { scope.launch { dashboard = load() } }) { Text("Refresh") }
    }
}
