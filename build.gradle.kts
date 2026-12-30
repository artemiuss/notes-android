// Declared once here, so that all modules share one copy of each plugin. AGP 9 compiles Kotlin itself and takes the
// Kotlin version from here.
plugins {
    id("com.android.application") version "9.5.3" apply false
    kotlin("jvm") version "2.5.0" apply false
    kotlin("plugin.compose") version "2.5.0" apply false
    kotlin("plugin.serialization") version "2.5.0" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
    id("io.github.takahirom.roborazzi") version "1.84.0" apply false
}
