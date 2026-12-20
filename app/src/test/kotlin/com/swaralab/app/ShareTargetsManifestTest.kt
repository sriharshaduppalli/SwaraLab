package com.swaralab.app

import com.swaralab.domain.config.AudioSpec
import com.swaralab.domain.config.ShareTargets
import com.swaralab.domain.layout.AppStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun fileProviderCoversStudioStorageForLegacyAndroidSharing() {
        val pathsXml = File("src/main/res/xml/file_paths.xml").readText()
        assertTrue(
            "FileProvider must expose ${AppStorage.ROOT}/ so Android 8-9 can share exports & invites without storage permission",
            pathsXml.contains("""path="${AppStorage.ROOT}/""""),
        )
    }

    @Test
    fun maxDecodeSecondsSupportsFullLengthKritisWithoutOverflow() {
        assertTrue("MAX_DECODE_SECONDS must cover >= 15 minutes", AudioSpec.MAX_DECODE_SECONDS >= 900)
        val highRateStereoBytes = 96_000L * 2L * AudioSpec.BYTES_PER_PCM16_SAMPLE * AudioSpec.MAX_DECODE_SECONDS
        assertTrue(highRateStereoBytes > 0L)
    }
}
