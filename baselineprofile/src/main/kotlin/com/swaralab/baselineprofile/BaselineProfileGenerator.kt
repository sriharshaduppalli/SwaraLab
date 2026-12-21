package com.swaralab.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the classes and methods used by cold start and the tab tour.
 *
 * The "Baseline profile" GitHub workflow runs this on a KVM emulator and uploads
 * the result merged with `app/src/main/baseline-prof.txt`. Locally it needs an
 * API 33+ device:
 * `gradlew :baselineprofile:connectedBenchmarkAndroidTest
 *   -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=BaselineProfile`
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(packageName = TARGET_PACKAGE) {
        coldStart()
        tourTabs()
    }
}
