import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("com.google.devtools.ksp")
    id("io.github.takahirom.roborazzi")
}

val personal = providers.gradleProperty("notes.personal").isPresent


// Google Play forbids apps that update themselves. "-Pnotes.noSelfUpdate" leaves out src/selfUpdate with the code, the
// texts and the permissions, and the look at GitHub too. The personal build has no releases, so it does not need them.
val selfUpdate = !personal && !providers.gradleProperty("notes.noSelfUpdate").isPresent

android {
    namespace = "io.github.artemiuss.notes"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // Google accepts an app ID with a signing key in one Cloud project only. "-Pnotes.personal" builds the version
        // for the project in Personal mode, which only its owner can sign in to. Both can be installed side by side.
        applicationId = if (personal) "io.github.artemiuss.notes" else "io.github.artemiuss.mdnotes"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "0.4.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The OAuth client in Google Cloud is tied to the signing key, so debug and release builds use the same one.
    // Without the file, as on CI, the builds are signed with the default debug key and cannot sign in to Google.
    val signing = File(System.getProperty("user.home"), ".config/notes-android/signing.properties")
    if (signing.exists()) {
        val properties = Properties().apply { signing.inputStream().use { load(it) } }
        signingConfigs.create("personal") {
            storeFile = File(properties.getProperty("storeFile"))
            storePassword = properties.getProperty("storePassword")
            keyAlias = properties.getProperty("keyAlias")
            keyPassword = properties.getProperty("storePassword")
        }
        buildTypes.configureEach { signingConfig = signingConfigs.getByName("personal") }
    } else {
        // Without this, the release build has no signature, and CI could not install it.
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("debug")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    // The menu of the app icon has to name the app ID. Android does not look up a string resource there.
    sourceSets.getByName("main").res.directories += if (personal) "src/personal/res" else "src/public/res"

    sourceSets.getByName("main").kotlin.directories += if (selfUpdate) "src/selfUpdate/kotlin" else "src/noSelfUpdate/kotlin"
    sourceSets.getByName("test").kotlin.directories += if (selfUpdate) "src/testSelfUpdate/kotlin" else "src/testNoSelfUpdate/kotlin"
    if (selfUpdate) sourceSets.getByName("main").res.directories += "src/selfUpdate/res"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        // New versions appear all the time and must not break an unchanged build.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
        // It takes he and id for other languages than the folders iw and in. ResourcesTest compares them.
        disable += "UnusedTranslation"
    }

    testOptions.unitTests {
        isIncludeAndroidResources = true
        // The comparison of the largest texts does not fit into the 512 MB that Gradle gives a process.
        all { it.maxHeapSize = "1g" }
        all { it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 2) }
    }
}

androidComponents.onVariants { variant ->
    if (selfUpdate) variant.sources.manifests.addStaticManifestFile("src/selfUpdate/AndroidManifest.xml")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":sync-core"))
    implementation(project(":drive"))
    implementation(project(":updates"))

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.work:work-runtime:2.12.0")
    // From 1.4, it works without a FragmentActivity and hides the differences between the Android versions.
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    val commonmark = "0.33.0"
    implementation("org.commonmark:commonmark:$commonmark")
    implementation("org.commonmark:commonmark-ext-gfm-tables:$commonmark")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:$commonmark")
    implementation("org.commonmark:commonmark-ext-task-list-items:$commonmark")
    implementation("org.commonmark:commonmark-ext-autolink:$commonmark")
    implementation("org.nibor.autolink:autolink:0.12.0")

    // Not Room 3: the sync engine needs plain blocking transactions, and Room 3 has only suspending ones.
    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation(kotlin("test-junit"))
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.84.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.84.0")
    testImplementation("androidx.work:work-testing:2.12.0")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
