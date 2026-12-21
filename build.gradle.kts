import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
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
val pinnedNdkVersion: String = libs.versions.ndk.get()

// Keeps configuration in the shared files under core/domain/.../config and
// .../layout. Each rule: what must not appear, and the only file allowed to hold it.
class ConfigRule(val name: String, val pattern: Regex, val allowedIn: String?, val mainOnly: Boolean)

val configRules = listOf(
    ConfigRule("absolute user path", Regex("""[A-Za-z]:[\\/]+Users[\\/]|/home/\w|/Users/\w"""), null, mainOnly = false),
    ConfigRule("feed URL", Regex("""raw\.githubusercontent\.com"""), "config/AppConfig.kt", mainOnly = true),
    ConfigRule("support email", Regex("""bysel\.trader@"""), "config/AppConfig.kt", mainOnly = true),
    ConfigRule("studio sample rate", Regex("""\b48_?000\b(?![.\d])"""), "config/AudioSpec.kt", mainOnly = true),
    ConfigRule("app storage path", Regex("\"swaralab/"), "layout/AppStorage.kt", mainOnly = true),
    ConfigRule(
        "share-app package",
        Regex("\"com\\.(whatsapp|instagram\\.android|google\\.android\\.youtube)"),
        "config/ShareTargets.kt",
        mainOnly = true,
    ),
)

fun findHardcodedConfig(roots: List<File>, repoRoot: File): List<String> {
    val violations = mutableListOf<String>()
    for (root in roots) {
        if (!root.isDirectory) continue
        for (file in root.walkTopDown()) {
            if (!file.isFile || file.extension !in setOf("kt", "py")) continue
            val path = file.invariantSeparatorsPath
            val isMain = "/src/main/" in path || "/tools/" in path
            for ((index, line) in file.readLines().withIndex()) {
                for (rule in configRules) {
                    if (rule.mainOnly && !isMain) continue
                    if (rule.allowedIn != null && path.endsWith(rule.allowedIn)) continue
                    if (!rule.pattern.containsMatchIn(line)) continue
                    val where = file.relativeTo(repoRoot).invariantSeparatorsPath
                    val hint = if (rule.allowedIn != null) " (belongs in ${rule.allowedIn})" else ""
                    violations += "$where:${index + 1}: ${rule.name}$hint"
                }
            }
        }
    }
    return violations
}

val checkHardcodedConfig = tasks.register("checkHardcodedConfig") {
    group = "verification"
    description = "Fails when paths, URLs or shared constants are hardcoded outside their config files."
    // Uses script-level helpers; cheap enough that it need not be cached.
    notCompatibleWithConfigurationCache("Calls root build script functions at execution time.")
    val sourceRoots = subprojects.map { it.file("src") } + rootProject.file("tools")
    val repoRoot = rootDir
    inputs.files(sourceRoots.map { fileTree(it) { include("**/*.kt", "**/*.py") } })
    doLast {
        val violations = findHardcodedConfig(sourceRoots, repoRoot)
        if (violations.isNotEmpty()) {
            throw GradleException("Hardcoded configuration found:\n" + violations.joinToString("\n"))
        }
    }
}

subprojects {
    tasks.matching { it.name == "check" }.configureEach { dependsOn(checkHardcodedConfig) }

    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            compileSdk = compileSdkLevel
            ndkVersion = pinnedNdkVersion
            defaultConfig {
                minSdk = minSdkLevel
                targetSdk = targetSdkLevel
            }
            compileOptions {
                sourceCompatibility = javaVersion
                targetCompatibility = javaVersion
            }
            lint {
                abortOnError = true
                checkDependencies = true
                htmlReport = true
                xmlReport = true
                sarifReport = true
                // Dependabot owns version currency (grouped PRs); lint would only duplicate it.
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
            }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            compileSdk = compileSdkLevel
            ndkVersion = pinnedNdkVersion
            defaultConfig {
                minSdk = minSdkLevel
            }
            compileOptions {
                sourceCompatibility = javaVersion
                targetCompatibility = javaVersion
            }
            lint {
                abortOnError = true
                htmlReport = true
                xmlReport = true
                sarifReport = true
                // Dependabot owns version currency (grouped PRs); lint would only duplicate it.
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
            }
        }
    }
    plugins.withId("com.android.test") {
        extensions.configure<com.android.build.api.dsl.TestExtension> {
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
    plugins.withId("org.jetbrains.kotlin.plugin.compose") {
        extensions.configure<ComposeCompilerGradlePluginExtension> {
            stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose_stability.conf"))
        }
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
