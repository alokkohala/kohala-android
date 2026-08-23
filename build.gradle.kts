// Kohala Mobile SDK for Kotlin/Android (KohalaMobile).
//
// Plain JVM library (no Android plugin needed) — works in Android apps
// (minSdk 26+) and server-side Kotlin alike. In this workspace the library
// is built/tested via scripts/build.sh and scripts/test.sh (no Gradle
// installed); these Gradle files are for consumers and CI.
plugins {
    kotlin("jvm") version "2.1.20"
    `java-library`
    `maven-publish`
}

group = "ai.kohala"
version = "1.1.1"

repositories {
    mavenCentral()
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    // `api`: JsonElement is part of this library's public surface
    // (raw passthrough endpoints + model `raw` fields).
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
}

kotlin {
    jvmToolchain(17)
}

// The test sources use a zero-dependency main()-based runner (see
// src/test/kotlin/ai/kohala/mobile/TestMain.kt) instead of JUnit, so the
// same suite runs with bare kotlinc in constrained environments.
tasks.register<JavaExec>("runSdkTests") {
    group = "verification"
    description = "Runs the KohalaMobile offline test suite."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("ai.kohala.mobile.TestMainKt")
}

tasks.named("check") {
    dependsOn("runSdkTests")
}

// Publishing to Maven Central is a maintainer-gated release step — see
// packages/README.md. `publishToMavenLocal` works out of the box.
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "kohala-mobile"
            from(components["java"])
            pom {
                name.set("KohalaMobile")
                description.set("Kotlin/Android client for the Kohala Mobile API (mk_ tokens)")
                url.set("https://kohala.ai/developers")
            }
        }
    }
}
