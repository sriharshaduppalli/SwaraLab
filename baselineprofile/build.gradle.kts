plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "com.swaralab.baselineprofile"
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

androidComponents {
    beforeVariants { it.enable = it.buildType == "benchmark" }
}

// Only the app APK is installed. Resolving its libraries here picks desktop
// "jvmstubs" variants of Compose/Lifecycle that do not exist for every version.
configurations.matching { it.name.endsWith("TestedApks") }.configureEach {
    isTransitive = false
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.benchmark.macro.junit4)
    implementation(libs.uiautomator)
}
