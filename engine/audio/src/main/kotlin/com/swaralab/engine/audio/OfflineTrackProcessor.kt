package com.swaralab.engine.audio

import com.swaralab.domain.config.AudioSpec
import com.swaralab.domain.audio.PcmWarp
import com.swaralab.domain.audio.TrackProcessingConfig
import com.swaralab.domain.audio.TrackProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class OfflineTrackProcessor : TrackProcessor {
    override suspend fun process(
        input: File,
        output: File,
        config: TrackProcessingConfig,
        onProgress: (Float) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        onProgress(0.05f)
        if (config.isIdentity()) {
            return@withContext false
        }
        val bed = BackingPcm.loadMono48k(input) ?: return@withContext false
        val pcm = bed.pcm
        onProgress(0.35f)
        val warped = PcmWarp.shiftAndStretch(
            samples = PcmWarp.toFloat(pcm),
            semitones = config.semitones,
            tempo = config.tempo,
            onProgress = { onProgress(0.35f + it * 0.5f) },
        )
        output.parentFile?.mkdirs()
        onProgress(0.9f)
        val ok = BackingPcm.writeWavMono(output, PcmWarp.toShort(warped), AudioSpec.SAMPLE_RATE_HZ)
        onProgress(if (ok) 1f else 0f)
        ok
    }
}
