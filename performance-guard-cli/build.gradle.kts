import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.maven.publish)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
}

application {
    mainClass.set("io.github.manihq.performanceguard.cli.MainKt")
    applicationName = "performance-guard"
}

dependencies {
    implementation(project(":performance-guard-report"))
    testImplementation(libs.junit)
}

// `java -jar performance-guard-cli-<version>-all.jar compare ...` for CI systems without Gradle.
val fatJar by tasks.registering(Jar::class) {
    archiveClassifier.set("all")
    manifest { attributes["Main-Class"] = "io.github.manihq.performanceguard.cli.MainKt" }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.map { it.output })
    from(configurations.runtimeClasspath.map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class")
}
tasks.assemble { dependsOn(fatJar) }
