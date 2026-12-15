// server/modules/whisper-server — TranscriptionApi, QueueWorker.
//
// Card: server/modules/whisper-server/AGENTS.md   Registry: modules.toml [module.server_whisper]
// Owns: /v1/audio/transcriptions + FIFO queue worker + job API, forwarding to the...
// Depends on: server, shared_api_contracts
// Cross-module calls go through the core ports or the app's own
// dependency wiring; this module never reaches into a sibling's code.
//
// Toolchain versions come from gradle/libs.versions.toml.

// Pure Kotlin/JVM server code: the SQLite job store and the queue worker.
plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_25  // read 2026-10-04 from https://docs.gradle.org/9.8.0/userguide/compatibility.html (Gradle 9.8.0 JavaVersion.VERSION_25)
    targetCompatibility = JavaVersion.VERSION_25  // read 2026-10-04 from https://docs.gradle.org/9.8.0/userguide/compatibility.html (Gradle 9.8.0 JavaVersion.VERSION_25)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)  // read 2026-10-04 from https://kotlinlang.org/docs/whatsnew24.html (KGP 2.4.20 JvmTarget.JVM_25)
    }
}

application {
    mainClass.set("dev.breaker.server.whisper.WhisperServerKt")
}

dependencies {
    implementation(libs.sqlite.jdbc)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(project(":shared:modules:api-contracts"))
    implementation(project(":shared:modules:seal"))
    testImplementation(libs.junit)
    testImplementation(libs.ktor.server.test.host)
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
    }
}

// Test-read repo file declared as a Gradle input (helper: gradle/test-reads-repo-files.gradle.kts,
// applied from the root build; paths are relative to the repository root).
extra["repoFileInputs"] = listOf(
    "shared/modules/api-contracts/examples/sealed_copy_vector.json",
)
