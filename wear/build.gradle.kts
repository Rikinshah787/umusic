buildscript {
    dependencies {
        // Keeps the Android plugin's built-in Kotlin on the same version as the Compose compiler.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
