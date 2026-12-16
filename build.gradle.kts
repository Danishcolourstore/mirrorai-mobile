plugins {
    kotlin("jvm") version "2.1.0" apply false
    kotlin("plugin.serialization") version "2.1.0" apply false
    kotlin("plugin.compose") version "2.1.0" apply false
    kotlin("android") version "2.1.0" apply false
    // AGP and the Kotlin plugins must share one classloader, so both are declared here.
    id("com.android.application") version "8.7.3" apply false
}
