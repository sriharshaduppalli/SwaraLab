package com.swaralab.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until

internal const val TARGET_PACKAGE = "com.swaralab.app"

private val TABS = listOf("New", "Trending", "Mentors", "Library", "You", "Home")
private const val WAIT_MS = 5_000L

internal fun MacrobenchmarkScope.coldStart() {
    pressHome()
    startActivityAndWait()
    device.wait(Until.hasObject(By.text("Home")), WAIT_MS)
}

/** Visits every top-level tab the way a new singer explores the app. */
internal fun MacrobenchmarkScope.tourTabs() {
    for (tab in TABS) {
        // Home also has a "Trending" shortcut card; the tab is the bottom-most match.
        val target = device.findObjects(By.text(tab)).maxByOrNull { it.visibleBounds.bottom } ?: continue
        target.click()
        device.waitForIdle()
        device.wait(Until.hasObject(By.text(tab)), WAIT_MS)
    }
}
