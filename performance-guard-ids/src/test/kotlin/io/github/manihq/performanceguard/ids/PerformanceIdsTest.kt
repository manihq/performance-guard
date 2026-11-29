package io.github.manihq.performanceguard.ids

import org.junit.Assert.assertEquals
import org.junit.Test

class PerformanceIdsTest {

    @Test
    fun `member function`() {
        val key = DeclarationKey("com.app.invoice.InvoiceRepository", null, "createInvoice", listOf("com.app.invoice.InvoiceRequest"))
        assertEquals(
            "com.app.invoice.InvoiceRepository#createInvoice(com.app.invoice.InvoiceRequest)",
            PerformanceIds.format(key),
        )
    }

    @Test
    fun `top-level extension function`() {
        val key = DeclarationKey("com.app.invoice", "kotlin.String", "toInvoiceNumber", listOf("kotlin.Int"))
        assertEquals("com.app.invoice#kotlin.String.toInvoiceNumber(kotlin.Int)", PerformanceIds.format(key))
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
        assertEquals("invoice.load", PerformanceIds.resolve(" invoice.load ", key))
        assertEquals("com.app.Repo#load()", PerformanceIds.resolve("", key))
        assertEquals("com.app.Repo#load()", PerformanceIds.resolve(null, key))
    }

    @Test
    fun `display names are short`() {
        assertEquals("InvoiceRepository#createInvoice", PerformanceIds.displayName("com.app.InvoiceRepository#createInvoice(com.app.Req)"))
        assertEquals("Inner#run", PerformanceIds.displayName("com.app.Outer.Inner#run()"))
        assertEquals("String.toInvoiceNumber", PerformanceIds.displayName("com.app#kotlin.String.toInvoiceNumber(kotlin.Int)"))
        assertEquals("invoice.load", PerformanceIds.displayName("invoice.load"))
    }

    @Test
    fun `vararg types follow the jvm`() {
        assertEquals("kotlin.IntArray", PerformanceIds.varargType("kotlin.Int"))
        assertEquals("kotlin.Array", PerformanceIds.varargType("kotlin.String"))
    }
}
