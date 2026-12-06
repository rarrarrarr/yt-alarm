plugins {
    id("com.android.application") version "9.5.2" apply false
    // Compose's compiler: the same version as the Kotlin AGP builds with (AGP 9.5.2 has Kotlin 2.2.10 built in).
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
