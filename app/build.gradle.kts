import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(keystorePropertiesFile.inputStream())
}

// Environment variables win so CI can sign from secrets; keystore.properties
// (gitignored) is the local fallback.
fun signingValue(env: String, key: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProperties.getProperty(key)

val signingStoreFile = signingValue("SWARALAB_KEYSTORE_FILE", "storeFile")
val signingStorePassword = signingValue("SWARALAB_KEYSTORE_PASSWORD", "storePassword")
val signingKeyAlias = signingValue("SWARALAB_KEY_ALIAS", "keyAlias")
val signingKeyPassword = signingValue("SWARALAB_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = listOf(signingStoreFile, signingStorePassword, signingKeyAlias, signingKeyPassword)
    .all { !it.isNullOrBlank() }

val versionPropertiesFile = rootProject.file("version.properties")
val versionProperties = Properties()
if (versionPropertiesFile.exists()) {
    versionProperties.load(versionPropertiesFile.inputStream())
}

val isBundleReleaseRequested = gradle.startParameter.taskNames.any { taskName ->
    taskName.contains("bundleRelease", ignoreCase = true)
}
val isCi = System.getenv("CI").equals("true", ignoreCase = true)

val currentCode = versionProperties.getProperty("versionCode")?.toInt()
    ?: error("version.properties is missing versionCode")
val currentName = versionProperties.getProperty("versionName")
    ?: error("version.properties is missing versionName")

// Local release builds bump the committed version.properties; CI builds the
// committed version as-is so tags and bundles always agree.
val (appVersionCode, appVersionName) = if (isBundleReleaseRequested && !isCi) {
    val nextCode = currentCode + 1
    val segments = currentName.split(".").toMutableList()
    val lastIndex = segments.lastIndex
    segments[lastIndex] = ((segments[lastIndex].toIntOrNull() ?: 0) + 1).toString()
    val nextName = segments.joinToString(".")
    versionPropertiesFile.writeText(
        "# Last built release. Auto-incremented on every bundleRelease build.\n" +
            "versionCode=$nextCode\n" +
            "versionName=$nextName\n",
    )
    nextCode to nextName
} else {
    currentCode to currentName
}

val releaseArtifactName = "SwaraLab-$appVersionName-$appVersionCode"

base {
    archivesName.set(releaseArtifactName)
}

// docs/gurus.json is the published teacher feed; the app bundles the same file
// as its offline fallback instead of keeping a second copy in src/main/assets.
abstract class BundleFeedAssets : DefaultTask() {
    @get:InputFiles
    abstract val feeds: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        feeds.files.forEach { it.copyTo(out.resolve(it.name), overwrite = true) }
    }
}

val bundleFeedAssets = tasks.register<BundleFeedAssets>("bundleFeedAssets") {
    feeds.from(rootProject.file("docs/gurus.json"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleFeedAssets, BundleFeedAssets::outputDir)
    }
}

val archivedReleasesDir = rootProject.file("releases")
tasks.matching { it.name == "bundleRelease" }.configureEach {
    val releaseOutputDirProvider = layout.buildDirectory.dir("outputs/bundle/release")
    val artifactName = releaseArtifactName
    // Top-level script vals are script members; reading one inside doLast would
    // capture the script object, which the configuration cache cannot serialize.
    val archiveDir = archivedReleasesDir
    doLast {
        val releaseOutputDir = releaseOutputDirProvider.get().asFile
        val builtAab = releaseOutputDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "aab" }
            .maxByOrNull { it.lastModified() }
        if (builtAab != null) {
            val releasesDir = archiveDir.apply { mkdirs() }
            val archived = releasesDir.resolve("$artifactName.aab")
            builtAab.copyTo(archived, overwrite = true)
            println("Archived release bundle: ${archived.absolutePath}")
        }
    }
}

android {
    namespace = "com.swaralab.app"
    defaultConfig {
        applicationId = "com.swaralab.app"
        versionCode = appVersionCode
        versionName = appVersionName
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(signingStoreFile!!)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // Release-like build for :baselineprofile. Shrunk but neither optimized
        // nor obfuscated: release builds rewrite the profile from source names,
        // and R8 class merging would record names that do not exist in source.
        // Debug-signed so it installs anywhere.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            proguardFiles("benchmark-rules.pro")
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:session"))
    implementation(project(":core:ui"))
    implementation(project(":engine:audio"))
    implementation(project(":engine:render"))
    implementation(project(":feature:library"))
    implementation(project(":feature:studio"))
    implementation(project(":feature:publish"))
    implementation(project(":feature:account"))
    implementation(platform(libs.compose.bom))
    implementation(libs.bundles.compose)
    implementation(libs.bundles.compose.screen)
    implementation(libs.navigation.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.splashscreen)
    implementation(libs.core.ktx)
    implementation(libs.profileinstaller)
    implementation(libs.play.app.update.ktx)
    implementation(libs.play.review.ktx)
    implementation(libs.androidx.fragment)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
}
