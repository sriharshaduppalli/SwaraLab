package com.swaralab.feature.publish

import com.swaralab.domain.model.PublishTarget
import org.junit.Assert.assertTrue
import org.junit.Test

class PublishCaptionTest {
    @Test
    fun buildsPlatformSpecificCaptionWithOptionalKey() {
        val reels = PublishCaption.build("Raag Yaman", PublishTarget.REELS, keyLabel = "C#")
        assertTrue(reels.contains("Raag Yaman (Key: C#)"))
        assertTrue(reels.contains("#Reels"))
        assertTrue(reels.contains("#SwaraLab"))

        val shorts = PublishCaption.build("  ", PublishTarget.SHORTS)
        assertTrue(shorts.contains("My take"))
        assertTrue(shorts.contains("#Shorts"))
    }
}
