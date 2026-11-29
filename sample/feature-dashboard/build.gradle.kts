plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":feature-cards"))
    implementation(project(":feature-profile"))
    implementation(project(":core"))
    testImplementation(libs.junit)
}
