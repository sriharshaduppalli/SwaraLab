import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Shared build settings for every module. Modules declare only their
// namespace, module-specific options and dependencies.
// `.java-version` is the single JDK pin (also read by CI and release-bundle.ps1).
val javaRelease: String = rootProject.file(".java-version").readText().trim()
val javaVersion: JavaVersion = JavaVersion.toVersion(javaRelease)
val compileSdkLevel = libs.versions.compileSdk.get().toInt()
val minSdkLevel = libs.versions.minSdk.get().toInt()
val targetSdkLevel = libs.versions.targetSdk.get().toInt()

subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            compileSdk = compileSdkLevel
            defaultConfig {
                minSdk = minSdkLevel
                targetSdk = targetSdkLevel
            }
            compileOptions {
                sourceCompatibility = javaVersion
                targetCompatibility = javaVersion
            }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            compileSdk = compileSdkLevel
            defaultConfig {
                minSdk = minSdkLevel
            }
            compileOptions {
                sourceCompatibility = javaVersion
                targetCompatibility = javaVersion
            }
        }
    }
    plugins.withId("org.jetbrains.kotlin.plugin.compose") {
        plugins.withId("com.android.application") {
            extensions.configure<com.android.build.api.dsl.ApplicationExtension> { buildFeatures { compose = true } }
        }
        plugins.withId("com.android.library") {
            extensions.configure<com.android.build.api.dsl.LibraryExtension> { buildFeatures { compose = true } }
        }
    }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = javaVersion
            targetCompatibility = javaVersion
        }
        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions { jvmTarget.set(JvmTarget.fromTarget(javaRelease)) }
        }
    }
    tasks.withType<Test>().configureEach {
        if (project.plugins.hasPlugin("org.jetbrains.kotlin.jvm")) useJUnit()
        // Tests resolve repo files (testdata/, build/mix-compare) from here, never absolute paths.
        systemProperty("swaralab.repoRoot", rootDir.absolutePath)
        testLogging {
            events("failed")
            exceptionFormat = TestExceptionFormat.FULL
        }
    }
}
