package io.github.manihq.performanceguard.sample.dashboard

import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.cards.CardRepository
import io.github.manihq.performanceguard.sample.cards.CardSummary
import io.github.manihq.performanceguard.sample.profile.ProfileRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class Dashboard(val profileCount: Int, val cards: CardSummary)

class DashboardService(
    private val cards: CardRepository = CardRepository(),
    private val profiles: ProfileRepository = ProfileRepository(),
) {
    /** Measures the whole screen load, including the guarded calls it makes in parallel. */
    @PerformanceGuard
    suspend fun loadDashboard(ownerId: String): Dashboard = coroutineScope {
        val found = async { profiles.search("Profile") }
        val list = async { cards.loadCards(ownerId) }
        Dashboard(found.await().size, cards.summarize(list.await()))
    }
}
