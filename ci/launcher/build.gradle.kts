import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// A home screen for the tests on an emulator, see docs/testing.md. It is not a part of the app.
plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.artemiuss.notes.launcher"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 26
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        warningsAsErrors = true
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
        // Nobody uses this app: it has no translations, no icon and nothing to back up.
        disable += setOf("SetTextI18n", "HardcodedText", "MissingApplicationIcon", "DataExtractionRules")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}
