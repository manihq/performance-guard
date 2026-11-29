package io.github.manihq.performanceguard.sample.profile

import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePerformanceTest {
    @Test
    fun searchFindsProfiles() {
        val repository = ProfileRepository()
        repeat(40) { assertTrue(repository.search("Profile 1").isNotEmpty()) }
    }
}
