import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
}

// Android consumes this module, so it must not depend on newer Java class files or APIs. The compiler does not notice
// Java APIs that are missing on Android 8 (minSdk 26), for example InputStream.readAllBytes.
kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.add("-Xjdk-release=17")
        allWarningsAsErrors = true
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// A check against the real Google Drive. Only its own task runs it.
val realDriveCheck: SourceSet = sourceSets.create("realDriveCheck")

kotlin.target.compilations {
    val main = getByName("main")
    val check = getByName("realDriveCheck") { associateWith(main) }
    getByName("test").associateWith(check)
}

dependencies {
    api(project(":sync-core"))
    api("com.squareup.okhttp3:okhttp:5.5.1")
    // Only the JSON tree is used, so the serialization compiler plugin is not needed.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation(kotlin("test"))
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register<JavaExec>("realDriveCheck") {
    description = "Checks this module and sync-core against the real Google Drive, inside the folder notes-sync-test."
    group = "verification"
    classpath = realDriveCheck.runtimeClasspath
    mainClass = "io.github.artemiuss.notes.drive.RealDriveCheckKt"
}
