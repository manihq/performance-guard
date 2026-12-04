plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
}

// AGP 9 compiles Kotlin itself (built-in Kotlin) and takes the JVM target from compileOptions.
android {
    namespace = "io.github.manihq.performanceguard.android"
    compileSdk = 35

    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    explicitApi()
}

dependencies {
    api(project(":performance-guard-runtime"))
}
