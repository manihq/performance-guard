package io.github.manihq.performanceguard.ksp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestTest {

    private fun entry(id: String) = ManifestEntry(
        id = id, displayName = id.substringAfterLast('.'), module = ":feature",
        packageName = "com.app", className = "com.app.Repo", functionName = "load",
        sourceFile = "Repo.kt", line = 10, isSuspend = true,
    )

    @Test
    fun `output is sorted and identical for the same input`() {
        val a = Manifest.toJson(":feature", listOf(entry("com.app.Repo#b()"), entry("com.app.Repo#a()")))
        val b = Manifest.toJson(":feature", listOf(entry("com.app.Repo#a()"), entry("com.app.Repo#b()")))
        assertEquals(a, b)
        assertTrue(a.indexOf("Repo#a()") < a.indexOf("Repo#b()"))
    }

    @Test
    fun `contains schema version and escapes strings`() {
        val json = Manifest.toJson(":f", listOf(entry("weird\"name")))
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("weird\\\"name"))
        assertTrue(json.contains("\"suspend\": true"))
    }

    @Test
    fun `nullable fields are written as null`() {
        val json = Manifest.toJson(":f", listOf(entry("x").copy(className = null, line = null, sourceFile = null)))
        assertTrue(json.contains("\"className\": null"))
        assertTrue(json.contains("\"line\": null"))
    }
}
