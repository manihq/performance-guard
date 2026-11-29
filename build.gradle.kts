import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.maven.publish) apply false
}

// Maven Central: io.github.manihq.performanceguard:<module>:<version> (from gradle.properties).
// JitPack serves multi-module builds as com.github.manihq.performance-guard:<module>:<tag>, so the
// coordinates follow it there. The Gradle plugin reads the same values, so it always adds the
// matching runtime, KSP processor and compiler plugin.
val onJitPack = System.getenv("JITPACK") == "true"
val publishGroup = if (onJitPack) "com.github.manihq.performance-guard" else providers.gradleProperty("GROUP").get()
val publishVersion = (if (onJitPack) System.getenv("VERSION") else null) ?: providers.gradleProperty("VERSION_NAME").get()

allprojects {
    group = publishGroup
    version = publishVersion
    plugins.withId("com.vanniktech.maven.publish") {
        extensions.configure<MavenPublishBaseExtension> {
            coordinates(publishGroup, project.name, publishVersion)
        }
    }
}
