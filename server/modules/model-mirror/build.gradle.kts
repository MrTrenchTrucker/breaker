// server/modules/model-mirror — the job that keeps the server's own copies of the hosted models.
//
// Card: server/modules/model-mirror/AGENTS.md   Registry: modules.toml [module.server_model_mirror]
// Owns: the daily upstream check by archive name, the download, the integrity check, the breaker_models volume.
// Depends on: server, shared_model_registry
// Cross-module calls go through the core ports or the app's own
// dependency wiring; this module never reaches into a sibling's code.
//
// Toolchain versions come from gradle/libs.versions.toml.

// Pure Kotlin/JVM server code with a main function and no network route of its own.
plugins {
    alias(libs.plugins.kotlin.jvm)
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
    mainClass.set("dev.breaker.server.modelmirror.MainKt")
}

dependencies {
    implementation(project(":shared:modules:model-registry"))
    implementation(libs.commons.compress)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
    }
}
