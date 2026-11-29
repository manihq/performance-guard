package io.github.manihq.performanceguard.sample.cards

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ordinary tests. With -PperformanceGuard=true they also produce timings for every
 * @PerformanceGuard function they call; nothing performance-specific is needed here.
 */
class CardPerformanceTest {

    private val repository = CardRepository()

    @Test
    fun loadsAndSummarizesCards() = runBlocking {
        repeat(40) {
            val cards = repository.loadCards("U$it")
            val summary = repository.summarize(cards)
            assertEquals(25, summary.count)
        }
    }

    @Test
    fun shortensTitles() {
        val card = Card("CARD-1", "U1", "Card number 12", pinned = false)
        repeat(40) { assertEquals("Card numb…", card.shortTitle()) }
    }
}
