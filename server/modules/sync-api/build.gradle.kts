// server/modules/sync-api — AuthApi, SyncApi, AdminApi.
//
// Card: server/modules/sync-api/AGENTS.md   Registry: modules.toml [module.server_sync_api]
// Owns: Auth (users, roles, agent tokens), sync, updates, retention, store clear, log policy.
// Depends on: server, shared_api_contracts
// Cross-module calls go through the core ports or the app's own
// dependency wiring; this module never reaches into a sibling's code.
//
// Toolchain versions come from gradle/libs.versions.toml.

// Pure Kotlin/JVM server code: the Ktor HTTP server, the SQLite account store.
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
    mainClass.set("dev.breaker.server.syncapi.SyncApiMainKt")
}

dependencies {
    implementation(project(":shared:modules:api-contracts"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.sqlite.jdbc)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.junit)
}

// The image of model-mirror copies that module's distribution, and the deploy scripts build it through
// this line: the update.sh and rollback.sh of release 1.0.0 name only sync-api, whisper-server and web-fe,
// and they build this release too. A build link only: no code of model-mirror is used here.
tasks.named("installDist") {
    dependsOn(":server:modules:model-mirror:installDist")
}

// Test-read repo file declared as a Gradle input (helper: gradle/test-reads-repo-files.gradle.kts,
// applied from the root build; paths are relative to the repository root).
extra["repoFileInputs"] = listOf(
    "shared/modules/api-contracts/openapi.yaml",
)

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
    }
}
