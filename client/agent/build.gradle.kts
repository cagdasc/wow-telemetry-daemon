plugins {
    alias(libs.plugins.kotlinJvm)
}

dependencies {
    implementation(project(":combat-log"))
    implementation(project(":domain"))
    implementation(libs.koin.core)
    implementation(libs.kotlinx.coroutines.core)

    implementation(platform(libs.spring.ai.bom))
    implementation(libs.spring.ai.client.chat)
    implementation(libs.spring.ai.ollama)

    testImplementation(libs.kotlin.test)
}
