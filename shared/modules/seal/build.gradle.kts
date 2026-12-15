// shared/modules/seal — sealed box (libsodium crypto_box_seal) opener and sealer.
//
// Card: shared/modules/seal/AGENTS.md   Registry: modules.toml [module.shared_seal]
// Owns: HSalsa20, SealedBox.open and SealedBox.seal, shared by the phone and the server.
// Depends on: shared
// Cross-module calls go through the core ports or the app's own
// dependency wiring; this module never reaches into a sibling's code.
//
// Toolchain versions come from gradle/libs.versions.toml.

// Pure Kotlin/JVM: this module must not gain Android imports.
plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.bouncycastle.bcprov)

    testImplementation(libs.junit)
}

// Test-read repo file declared as a Gradle input (helper: gradle/test-reads-repo-files.gradle.kts,
// applied from the root build; paths are relative to the repository root).
extra["repoFileInputs"] = listOf(
    "shared/modules/api-contracts/examples/sealed_copy_vector.json",
)
