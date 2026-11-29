plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.android.application) apply false
    id("io.github.manihq.performance-guard")
}

performanceGuard {
    // Instrumentation is switched on per run with -PperformanceGuard=true.
    variants.set(setOf("debug"))
    thresholds.set(mapOf("p50" to 0.20, "p95" to 0.25))
    minimumSamples.set(30)
    noiseFloorMillis.set(1.0)
    baselineFile.set(layout.projectDirectory.file("performance-baseline.json"))
    devicePackage.set("io.github.manihq.performanceguard.sample")
}

subprojects {
    tasks.withType<Test>().configureEach {
        // Used by CI to prove the check catches a slowdown: -PsampleSlowdownMs=15
        systemProperty("sample.slowdownMs", providers.gradleProperty("sampleSlowdownMs").getOrElse("0"))
        // Changing this re-runs the tests, so every check measures a fresh run.
        systemProperty("sample.run", providers.gradleProperty("sampleRun").getOrElse("1"))
    }
}
