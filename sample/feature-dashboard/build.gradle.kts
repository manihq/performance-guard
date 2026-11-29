plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":feature-invoice"))
    implementation(project(":feature-customer"))
    implementation(project(":core"))
    testImplementation(libs.junit)
}
