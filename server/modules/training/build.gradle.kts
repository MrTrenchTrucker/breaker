// server/modules/training — TrainingApi.
//
// Card: server/modules/training/AGENTS.md   Registry: modules.toml [module.server_training]
// Owns: Per-user voice phrase model training (CPU; GPU via Local Inference).
// Depends on: server, shared_api_contracts
// Cross-module calls go through the core ports or the app's own
// dependency wiring; this module never reaches into a sibling's code.
//
// Toolchain versions come from gradle/libs.versions.toml.

// Kotlin/JVM + Ktor HTTP service (ADR-017): the routes, the SQLite store and the
// job worker. The trainer itself is a child process (ADR-057, proposed).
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
    mainClass.set("dev.breaker.server.training.TrainingServerKt")
    // The SQLite driver loads the library the image extracts at build (its /tmp is noexec), so the
    // flags that point it there are written into the launcher's DEFAULT_JVM_OPTS: an operator's
    // JAVA_OPTS adds to them, it does not replace them.
    applicationDefaultJvmArgs = listOf(
        "-Dorg.sqlite.lib.path=/opt/breaker/training/native",
        "-Dorg.sqlite.lib.name=libsqlitejdbc.so",
        "--enable-native-access=ALL-UNNAMED",
    )
}

dependencies {
    implementation(libs.sqlite.jdbc)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.commons.compress)
    implementation(project(":shared:modules:api-contracts"))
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
    "shared/modules/api-contracts/examples/training_sample_receipt.json",
)
