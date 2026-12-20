package com.swaralab.app

import com.swaralab.domain.config.ShareTargets
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ShareTargetsManifestTest {
    @Test
    fun manifestQueriesListExactlyTheShareTargets() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val queries = manifest.substringAfter("<queries>").substringBefore("</queries>")
        val declared = Regex("""<package\s+android:name="([^"]+)"""").findAll(queries).map { it.groupValues[1] }.toSet()

        assertEquals(ShareTargets.all.toSet(), declared)
    }
}
