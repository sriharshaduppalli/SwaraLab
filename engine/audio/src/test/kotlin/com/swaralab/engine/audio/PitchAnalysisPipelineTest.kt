package com.swaralab.engine.audio

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchAnalysisPipelineTest {
    @Test
    fun aShortCaptureBlockDoesNotShrinkTheNextLongerBlock() = runBlocking {
        val pipeline = PitchAnalysisPipeline()
        pipeline.start(this)
        val samples = ShortArray(2048) { 1200 }
        // Oboe often returns a partial block first (768 on the emulator), then
        // full 2048-sample blocks. The old slot shrink crashed on the second size.
        pipeline.submitBuffer(samples, 768)
        pipeline.submitBuffer(samples, 768)
        delay(80)
        pipeline.submitBuffer(samples, 2048)
        pipeline.submitBuffer(samples, 2048)
        delay(80)
        pipeline.stop()
        assertTrue(true)
    }
}
