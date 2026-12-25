// shared/modules/info-pages — How it works and About: how-it-works.txt, about.txt, pictures/, the About layout, the Kotlin reader, the JavaScript reader.
//
// Card: shared/modules/info-pages/AGENTS.md   Registry: modules.toml [module.shared_info_pages]
// Owns: the one source of the How it works and About pages, the About layout, their pictures, and the two readers of that source.
// Depends on: shared
// Consumers: android/ui (Kotlin reader + pictures from this jar), server/web-fe (copies src/main/resources/info-pages
// into its served tree at assemble, the way it copies shared/modules/web-libs; ADR-065).
//
// Toolchain versions come from gradle/libs.versions.toml.

// Pure Kotlin/JVM: this module must not gain Android imports.
plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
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

dependencies {
    testImplementation(libs.junit)
}

// Test-read repo files declared as Gradle inputs (helper: gradle/test-reads-repo-files.gradle.kts,
// applied from the root build; paths are relative to the repository root).
extra["repoFileInputs"] = listOf(
    "shared/modules/info-pages/AGENTS.md",
)
extra["repoFolderInputs"] = listOf(
    "tests/fixtures/info-pages",
)
