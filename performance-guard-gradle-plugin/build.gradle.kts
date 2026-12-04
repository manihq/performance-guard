import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.maven.publish)
    `java-gradle-plugin`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        // Gradle 8.x runs build logic with Kotlin 1.9; keep the plugin readable by it.
        apiVersion.set(KotlinVersion.KOTLIN_1_8)
        languageVersion.set(KotlinVersion.KOTLIN_1_8)
    }
}

dependencies {
    compileOnly(libs.kotlin.gradle.plugin.api)
    compileOnly(libs.kotlin.gradle.plugin)
    // Applied to consumer modules, so it must be on the plugin's runtime classpath.
    implementation(libs.ksp.gradle.plugin)
    implementation(project(":performance-guard-report"))

    testImplementation(libs.junit)
    testImplementation(gradleTestKit())
}

gradlePlugin {
    plugins {
        create("performanceGuard") {
            id = "io.github.manihq.performance-guard"
            implementationClass = "io.github.manihq.performanceguard.gradle.PerformanceGuardPlugin"
            displayName = "Performance Guard"
            description = "Function-level performance regression detection for Android and Kotlin"
        }
    }
}

// The plugin adds the runtime, KSP processor and compiler plugin with its own coordinates.
val generateCoordinates = tasks.register("generateCoordinates") {
    val group = project.group.toString()
    val version = project.version.toString()
    val output = layout.buildDirectory.dir("generated/coordinates")
    inputs.property("group", group)
    inputs.property("version", version)
    outputs.dir(output)
    doLast {
        val file = output.get().file("io/github/manihq/performanceguard/gradle/coordinates.properties").asFile
        file.parentFile.mkdirs()
        file.writeText("group=$group\nversion=$version\n")
    }
}
sourceSets.main { resources.srcDir(generateCoordinates) }
