package io.github.manihq.performanceguard.ids

import org.junit.Assert.assertEquals
import org.junit.Test

class PerformanceIdsTest {

    @Test
    fun `member function`() {
        val key = DeclarationKey("com.app.cards.CardRepository", null, "loadCards", listOf("com.app.cards.CardQuery"))
        assertEquals(
            "com.app.cards.CardRepository#loadCards(com.app.cards.CardQuery)",
            PerformanceIds.format(key),
        )
    }

    @Test
    fun `top-level extension function`() {
        val key = DeclarationKey("com.app.cards", "kotlin.String", "toCardTitle", listOf("kotlin.Int"))
        assertEquals("com.app.cards#kotlin.String.toCardTitle(kotlin.Int)", PerformanceIds.format(key))
    }

    @Test
    fun `no parameters`() {
        assertEquals("com.app.Dashboard#load()", PerformanceIds.format(DeclarationKey("com.app.Dashboard", null, "load", emptyList())))
    }

    @Test
    fun `overloads get different ids`() {
        val a = PerformanceIds.format(DeclarationKey("A", null, "f", listOf("kotlin.Int")))
        val b = PerformanceIds.format(DeclarationKey("A", null, "f", listOf("kotlin.String")))
        assert(a != b)
    }

    @Test
    fun `explicit name wins over the derived id`() {
        val key = DeclarationKey("com.app.Repo", null, "load", emptyList())
        assertEquals("cards.load", PerformanceIds.resolve(" cards.load ", key))
        assertEquals("com.app.Repo#load()", PerformanceIds.resolve("", key))
        assertEquals("com.app.Repo#load()", PerformanceIds.resolve(null, key))
    }

    @Test
    fun `display names are short`() {
        assertEquals("CardRepository#loadCards", PerformanceIds.displayName("com.app.CardRepository#loadCards(com.app.Query)"))
        assertEquals("Inner#run", PerformanceIds.displayName("com.app.Outer.Inner#run()"))
        assertEquals("String.toCardTitle", PerformanceIds.displayName("com.app#kotlin.String.toCardTitle(kotlin.Int)"))
        assertEquals("cards.load", PerformanceIds.displayName("cards.load"))
    }

    @Test
    fun `vararg types follow the jvm`() {
        assertEquals("kotlin.IntArray", PerformanceIds.varargType("kotlin.Int"))
        assertEquals("kotlin.Array", PerformanceIds.varargType("kotlin.String"))
    }
}
