// Top-level build file — plugin versions live here, applied per-module.
plugins {
    id("com.android.application") version "9.5.1" apply false
    // No org.jetbrains.kotlin.android declaration: AGP 9's built-in Kotlin
    // supplies it, and applying the standalone plugin is refused.
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
