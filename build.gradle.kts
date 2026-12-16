plugins {
    kotlin("jvm") version "2.1.0" apply false
    kotlin("plugin.serialization") version "2.1.0" apply false
    kotlin("plugin.compose") version "2.1.0" apply false
    kotlin("android") version "2.1.0" apply false
    // The Android Gradle Plugin version is declared in app/build.gradle.kts so the
    // pure-Kotlin core can build and test on machines without Google's Maven.
}
