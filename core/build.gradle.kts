plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
val phoneProotTests = providers.gradleProperty("phoneProot").orNull == "true"
tasks.test {
    // OpenJDK 17 NIO accept is not awakened by close under this Android proot host.
    // Apply only to the test JVM on explicit phone builds; no assertions are skipped.
    if (phoneProotTests) jvmArgs("-Djdk.net.usePlainSocketImpl=true")
    maxParallelForks = 1
    testLogging { events("passed", "failed", "skipped") }
}
