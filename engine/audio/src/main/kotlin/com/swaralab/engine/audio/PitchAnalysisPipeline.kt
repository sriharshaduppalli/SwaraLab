package com.swaralab.engine.audio

import com.swaralab.domain.audio.AutocorrelationPitchDetector
import com.swaralab.domain.audio.PitchDetector
import com.swaralab.domain.audio.PitchSample
import com.swaralab.domain.audio.VocalMetrics
import com.swaralab.domain.audio.VocalSignalAnalyzer
import com.swaralab.domain.config.AudioSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ArrayBlockingQueue

/**
 * Pitch work stays off the Oboe callback. Uses a fixed pool of preallocated
 * dual ShortArray + FloatArray slots so live singing produces zero per-frame
 * array allocations or GC pauses.
 */
class PitchAnalysisPipeline(
    private val pitchDetector: PitchDetector = AutocorrelationPitchDetector(),
    private val sampleRate: Int = AudioSpec.SAMPLE_RATE_HZ,
) {
    private class FrameSlot(capacity: Int = MAX_SLOT_SAMPLES) {
        var shorts = ShortArray(capacity)
        var floats = FloatArray(capacity)
        var length = 0

        fun ensureCapacity(needed: Int) {
            if (shorts.size < needed) {
                shorts = ShortArray(needed)
                floats = FloatArray(needed)
            }
        }
    }

    private val freeSlots = ArrayBlockingQueue<FrameSlot>(POOL_SIZE).apply {
        repeat(POOL_SIZE) { offer(FrameSlot()) }
    }
    private val filledSlots = ArrayBlockingQueue<FrameSlot>(POOL_SIZE)

    private val _currentPitch = MutableStateFlow<PitchSample?>(null)
    val currentPitch: StateFlow<PitchSample?> = _currentPitch.asStateFlow()
    private val _metrics = MutableStateFlow(VocalMetrics())
    val metrics: StateFlow<VocalMetrics> = _metrics.asStateFlow()
    private var job: Job? = null
    private var skip = 0
    @Volatile private var rootSemitone: Int = 0

    fun setRootSemitone(value: Int) {
        rootSemitone = value
    }

    fun submitBuffer(samples: ShortArray, length: Int) {
        if (length < 512) return
        skip += 1
        if (skip % 2 != 0) return
        val slot = freeSlots.poll() ?: return
        slot.ensureCapacity(length)
        val dstShorts = slot.shorts
        val dstFloats = slot.floats
        for (i in 0 until length) {
            val s = samples[i]
            dstShorts[i] = s
            dstFloats[i] = s / 32768f
        }
        slot.length = length
        if (!filledSlots.offer(slot)) {
            freeSlots.offer(slot)
        }
    }

    fun start(scope: CoroutineScope) {
        stop()
        _currentPitch.value = null
        job = scope.launch {
            while (isActive) {
                val slot = filledSlots.poll()
                if (slot != null) {
                    try {
                        val len = slot.length
                        val pitchSlice = if (slot.floats.size == len) {
                            slot.floats
                        } else {
                            // AutocorrelationPitchDetector reads floats.size; resize once to match capture block size (2048).
                            FloatArray(len).also { resized ->
                                System.arraycopy(slot.floats, 0, resized, 0, len)
                                slot.floats = resized
                            }
                        }
                        val sample = pitchDetector.process(pitchSlice, sampleRate, System.currentTimeMillis())
                        _currentPitch.value = sample
                        _metrics.value = VocalSignalAnalyzer.analyzeFrame(
                            samples = slot.shorts,
                            length = len,
                            sampleRate = sampleRate,
                            previous = _metrics.value,
                            rootSemitone = rootSemitone,
                        )
                    } finally {
                        freeSlots.offer(slot)
                    }
                }
                delay(30)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        while (true) {
            val drained = filledSlots.poll() ?: break
            freeSlots.offer(drained)
        }
        _currentPitch.value = null
    }

    private companion object {
        const val POOL_SIZE = 8
        const val MAX_SLOT_SAMPLES = 2048
    }
}
