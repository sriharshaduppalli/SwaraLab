pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// AGP's lint, Unified Test Platform and plugin classpath pull old netty, Bouncy Castle,
// protobuf, guava, jose4j and jdom2. Raise every resolution (build scripts included) to the
// security* floors in gradle/libs.versions.toml; never downgrades or crosses a major line.
val securityFloors: Map<String, String> = file("gradle/libs.versions.toml").readLines()
    .dropWhile { it.trim() != "[versions]" }
    .drop(1)
    .takeWhile { !it.trim().startsWith("[") }
    .mapNotNull { Regex("""^\s*(security\w+)\s*=\s*"([^"]+)"""").find(it)?.destructured }
    .associate { (key, value) -> key to value }

fun versionParts(version: String): List<Int> =
    Regex("""\d+""").findAll(version.substringBefore('-')).map { it.value.toInt() }.toList()

fun isOlder(version: String, floor: String): Boolean {
    val a = versionParts(version)
    val b = versionParts(floor)
    for (i in 0 until maxOf(a.size, b.size)) {
        val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (diff != 0) return diff < 0
    }
    return false
}

fun securityFloorFor(group: String, name: String, version: String): String? {
    fun floor(key: String) = securityFloors.getValue(key)
    return when {
        group == "io.netty" && version.startsWith("4.1.") -> floor("securityNetty")
        group == "org.bouncycastle" && name.endsWith("-jdk18on") -> floor("securityBouncyCastle")
        group == "com.google.guava" && name == "guava" ->
            floor("securityGuava") + if (version.endsWith("-android")) "-android" else "-jre"
        group == "com.google.protobuf" && name.startsWith("protobuf-") && version.startsWith("3.") ->
            floor("securityProtobuf")
        group == "org.bitbucket.b_c" && name == "jose4j" -> floor("securityJose4j")
        group == "org.jdom" && name == "jdom2" -> floor("securityJdom2")
        group == "org.apache.commons" && name == "commons-lang3" -> floor("securityCommonsLang3")
        group == "org.apache.httpcomponents" && name == "httpclient" -> floor("securityHttpClient")
        group == "com.squareup.wire" && name == "wire-runtime" && version.startsWith("6.") -> floor("securityWire")
        else -> null
    }?.takeIf { isOlder(version, it) }
}

val applySecurityFloors = Action<DependencyResolveDetails> {
    val version = requested.version ?: return@Action
    securityFloorFor(requested.group, requested.name, version)?.let { patched ->
        useVersion(patched)
        because("security floor from gradle/libs.versions.toml")
    }
}

gradle.beforeProject {
    buildscript.configurations.configureEach { resolutionStrategy.eachDependency(applySecurityFloors) }
    configurations.configureEach { resolutionStrategy.eachDependency(applySecurityFloors) }
}

rootProject.name = "SwaraLab"

include(
    ":app",
    ":baselineprofile",
    ":core:domain",
    ":core:session",
    ":core:ui",
    ":engine:audio",
    ":engine:render",
    ":feature:library",
    ":feature:studio",
    ":feature:publish",
    ":feature:account",
)
