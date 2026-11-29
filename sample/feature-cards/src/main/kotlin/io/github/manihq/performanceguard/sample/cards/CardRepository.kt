package io.github.manihq.performanceguard.sample.cards

import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Card(val id: String, val ownerId: String, val title: String, val pinned: Boolean)

data class CardSummary(val count: Int, val pinned: Int, val longestTitle: Int)

class CardRepository {

    @PerformanceGuard
    suspend fun loadCards(ownerId: String): List<Card> = withContext(Dispatchers.IO) {
        Work.io(20 + Work.injectedSlowdownMs)
        (1..25).map { Card("CARD-$ownerId-$it", ownerId, title = "Card number $it", pinned = it % 3 == 0) }
    }

    @PerformanceGuard
    fun summarize(cards: List<Card>): CardSummary {
        Work.io(5)
        return CardSummary(cards.size, cards.count { it.pinned }, cards.maxOfOrNull { it.title.length } ?: 0)
    }
}

/** Explicit name: the baseline survives renaming the function or moving the file. */
@PerformanceGuard(name = "cards.shortTitle")
fun Card.shortTitle(maxLength: Int = 10): String {
    Work.io(2)
    return if (title.length <= maxLength) title else title.take(maxLength - 1) + "…"
}
