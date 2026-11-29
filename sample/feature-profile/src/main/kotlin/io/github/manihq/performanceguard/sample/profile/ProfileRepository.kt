package io.github.manihq.performanceguard.sample.profile

import io.github.manihq.performanceguard.PerformanceGuard
import io.github.manihq.performanceguard.sample.Work

data class Profile(val id: String, val name: String)

class ProfileRepository {
    private val profiles = (1..500).map { Profile("U$it", "Profile $it") }

    @PerformanceGuard
    fun search(query: String): List<Profile> {
        Work.io(10)
        return profiles.filter { it.name.contains(query, ignoreCase = true) }
    }

    /** Guarded but never called by a test: shows up as "not exercised" in the report. */
    @PerformanceGuard
    fun exportAll(): String = profiles.joinToString("\n") { "${it.id},${it.name}" }
}
