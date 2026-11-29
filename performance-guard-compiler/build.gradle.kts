import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.maven.publish)
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        optIn.add("org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi")
    }
}

// performance-guard-ids is shared with the KSP processor so both produce identical IDs.
// It is only on the compiler's classpath, never on the app's.
dependencies {
    compileOnly(libs.kotlin.compiler.embeddable)
    implementation(project(":performance-guard-ids"))

    testImplementation(libs.kotlin.compiler.embeddable)
    testImplementation(project(":performance-guard-runtime"))
    testImplementation(project(":performance-guard-annotations"))
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}

tasks.test {
    // The behaviour tests compile Kotlin sources with this plugin loaded from its real jar.
    val pluginJar = tasks.jar.flatMap { it.archiveFile }
    val idsJar = project(":performance-guard-ids").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    inputs.file(pluginJar)
    inputs.file(idsJar)
    doFirst {
        systemProperty("pg.pluginJar", pluginJar.get().asFile.absolutePath)
        systemProperty("pg.idsJar", idsJar.get().asFile.absolutePath)
    }
}
