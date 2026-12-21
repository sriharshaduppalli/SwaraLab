package com.swaralab.domain.audio

import com.swaralab.domain.model.ScaleMode
import com.swaralab.domain.model.VocalChain
import com.swaralab.domain.model.VocalPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mix-only vocal cleanup. The recorded take stays dry; this runs on the bounce.
 * Spectral noise reduction, de-ess, breath control, EQ, dynamics, then
 * musical delay/reverb from a dry copy so tails do not feed themselves.
 */
object VocalMixProcessor {
    fun applyChain(
        samples: FloatArray,
        sampleRate: Int,
        chain: VocalChain,
        keyName: String? = "C",
        mode: ScaleMode? = null,
    ) {
        if (samples.isEmpty() || !chain.enabled) return
        val hp = if (chain.preset == VocalPreset.RADIO) 82.0 else 68.0
        highPass(samples, sampleRate, cutoffHz = hp)
        val denoise = chain.denoise.coerceIn(0f, 1f)
        if (denoise > 0.02f) spectralDenoise(samples, sampleRate, denoise)
        val gateAmt = chain.noiseGate.coerceIn(0f, 1f).let { gate ->
            if (gate > 0.01f) {
                gate
            } else if (chain.preset == VocalPreset.CUSTOM || denoise <= 0.02f) {
                0f
            } else if (chain.preset == VocalPreset.STAGE) {
                0.30f
            } else {
                0.48f + denoise * 0.28f
            }
        }
        if (gateAmt > 0.02f) gateGaps(samples, gateAmt)
        if (gateAmt > 0.08f) tameKnocks(samples, sampleRate)
        val breath = chain.breathReduction.coerceIn(0f, 1f)
        if (breath > 0.02f) reduceBreaths(samples, sampleRate, breath)
        val deEss = chain.deEss.coerceIn(0f, 1f)
        if (deEss > 0.02f) deEss(samples, sampleRate, deEss)
        if (chain.pitchCorrect > 0.04f) {
            correctPitchToKey(
                samples,
                sampleRate,
                keyName,
                mode,
                chain.pitchCorrect,
                speed = chain.pitchSpeed,
            )
        }
        applyEq(samples, sampleRate, chain)
        if (chain.compression > 0.02f || chain.rider > 0.02f) {
            compress(samples, sampleRate, chain.compression, chain.rider)
        }
        if (chain.thicken > 0.04f) {
            thicken(samples, sampleRate, chain.thicken)
        }
        val wet = chain.effectAmount.coerceIn(0f, 1f)
        val wantDelay = chain.delay > 0.01f && wet > 0.01f
        val wantReverb = chain.reverb > 0.01f && wet > 0.01f
        if (wantDelay || wantReverb) {
            addDelayAndReverbInPlace(
                samples = samples,
                sampleRate = sampleRate,
                delayAmount = if (wantDelay) chain.delay * wet else 0f,
                reverbAmount = if (wantReverb) chain.reverb * wet else 0f,
            )
        }
        if (denoise > 0.02f) suppressResidualHiss(samples, sampleRate, denoise)
        if (gateAmt > 0.02f) gateGaps(samples, (gateAmt * 0.72f).coerceIn(0.12f, 0.82f))
        if (gateAmt > 0.08f) tameKnocks(samples, sampleRate)
        if (abs(chain.outputGainDb) > 0.05f) {
            val gain = 10.0.pow(chain.outputGainDb / 20.0).toFloat()
            for (i in samples.indices) samples[i] *= gain
        }
        val durationMs = (samples.size * 1000L / sampleRate).toInt()
        val fadeOutMs = (400 + chain.fadeOut * 1_600f).toInt().coerceAtMost((durationMs / 5).coerceAtLeast(40))
        fadeEnds(samples, sampleRate, fadeInMs = 45, fadeOutMs = fadeOutMs)
    }

    fun spreadStereo(
        mono: FloatArray,
        sampleRate: Int,
        chain: VocalChain,
    ): Pair<FloatArray, FloatArray> {
        val wetAmt = chain.effectAmount.coerceIn(0f, 1f)
        val width = when (chain.preset) {
            VocalPreset.RAW -> 0.02f
            VocalPreset.CLOSE -> 0.28f
            VocalPreset.STAGE -> 0.50f
            VocalPreset.RADIO -> 0.30f
            VocalPreset.BRIGHT -> 0.32f
            VocalPreset.CUSTOM -> 0.10f + chain.thicken.coerceIn(0f, 1f) * 0.28f
        } * wetAmt
        val left = FloatArray(mono.size)
        val right = FloatArray(mono.size)
        if (width < 0.03f) {
            for (i in mono.indices) {
                left[i] = mono[i]
                right[i] = mono[i]
            }
            return left to right
        }
        val body = bandLimitedBody(mono, sampleRate)
        val haas = ((sampleRate * 0.011).toInt()).coerceAtLeast(1)
        for (i in mono.indices) {
            val dry = mono[i]
            val delayed = if (i >= haas) body[i - haas] else 0f
            left[i] = dry
            right[i] = dry * (1f - width * 0.18f) + delayed * (width * 0.48f)
        }
        val room = when (chain.preset) {
            VocalPreset.STAGE -> 0.22f
            VocalPreset.CLOSE -> 0.08f
            VocalPreset.RADIO -> 0.07f
            VocalPreset.BRIGHT -> 0.06f
            VocalPreset.CUSTOM -> 0.04f + chain.thicken.coerceIn(0f, 1f) * 0.08f
            VocalPreset.RAW -> 0f
        } * wetAmt
        addStereoRoom(left, right, body, sampleRate, room)
        tameSideAir(left, right, sampleRate)
        return left to right
    }

    private fun bandLimitedBody(mono: FloatArray, sampleRate: Int): FloatArray {
        val body = mono.copyOf()
        highPass(body, sampleRate, cutoffHz = 280.0)
        val lp = Biquad.lowPass(sampleRate, 4_200.0)
        for (i in body.indices) body[i] = lp.process(body[i])
        return body
    }

    private fun tameSideAir(left: FloatArray, right: FloatArray, sampleRate: Int) {
        val n = min(left.size, right.size)
        if (n <= 0) return
        val hp = Biquad.highPass(sampleRate, 6_800.0)
        for (i in 0 until n) {
            val mid = (left[i] + right[i]) * 0.5f
            val side = (left[i] - right[i]) * 0.5f
            val air = hp.process(side)
            val cleaned = side - air * 0.72f
            left[i] = mid + cleaned
            right[i] = mid - cleaned
        }
    }

    private fun addStereoRoom(
        left: FloatArray,
        right: FloatArray,
        dry: FloatArray,
        sampleRate: Int,
        amount: Float,
    ) {
        if (amount < 0.02f || dry.isEmpty()) return
        val leftTaps = intArrayOf(
            (sampleRate * 0.031).toInt(),
            (sampleRate * 0.071).toInt(),
            (sampleRate * 0.127).toInt(),
        )
        val rightTaps = intArrayOf(
            (sampleRate * 0.037).toInt(),
            (sampleRate * 0.089).toInt(),
            (sampleRate * 0.149).toInt(),
        )
        val weights = floatArrayOf(0.22f, 0.14f, 0.08f)
        val mix = amount * 0.22f
        val lpL = Biquad.lowPass(sampleRate, 4_200.0)
        val lpR = Biquad.lowPass(sampleRate, 3_900.0)
        for (i in dry.indices) {
            var roomL = 0f
            var roomR = 0f
            for (t in leftTaps.indices) {
                val li = i - leftTaps[t]
                val ri = i - rightTaps[t]
                if (li >= 0) roomL += dry[li] * weights[t]
                if (ri >= 0) roomR += dry[ri] * weights[t]
            }
            left[i] += lpL.process(roomL) * mix
            right[i] += lpR.process(roomR) * mix
        }
    }

    fun finishMaster(
        samples: FloatArray,
        targetLufs: Float = -14f,
        truePeakDbtp: Float = -1f,
    ) {
        if (samples.isEmpty()) return
        var sumSq = 0.0
        var peak = 0f
        for (sample in samples) {
            val mag = abs(sample)
            if (mag > peak) peak = mag
            sumSq += sample * sample
        }
        val rms = sqrt(sumSq / samples.size).toFloat()
        if (rms < 1e-6f) return
        val targetRms = 10.0.pow(targetLufs / 20.0).toFloat().coerceIn(0.06f, 0.28f)
        val ceiling = 10.0.pow(truePeakDbtp / 20.0).toFloat().coerceIn(0.68f, 0.97f)
        val headroom = (ceiling / peak.coerceAtLeast(1e-6f)).coerceAtLeast(0.22f)
        val loudnessGain = (targetRms / rms).coerceIn(0.35f, min(1.28f, headroom))
        val peakAfter = (peak * loudnessGain).coerceAtLeast(1e-6f)
        val scale = if (peakAfter > ceiling) ceiling / peakAfter else loudnessGain
        for (i in samples.indices) {
            samples[i] = (samples[i] * scale).coerceIn(-ceiling, ceiling)
        }
    }

    internal fun noiseFloor(samples: FloatArray): Float {
        var sumSq = 0.0
        for (sample in samples) sumSq += sample * sample
        return sqrt(sumSq / samples.size.coerceAtLeast(1)).toFloat()
    }

    private fun highPass(samples: FloatArray, sampleRate: Int, cutoffHz: Double) {
        val rc = 1.0 / (2.0 * PI * cutoffHz)
        val dt = 1.0 / sampleRate
        val a = (rc / (rc + dt)).toFloat()
        var prevX = samples.firstOrNull() ?: return
        var prevY = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val y = a * (prevY + x - prevX)
            samples[i] = y
            prevX = x
            prevY = y
        }
    }

    private val HANN_1024 = FloatArray(1024) { i ->
        (0.5f * (1.0 - cos(2.0 * PI * i / 1023.0)).toFloat())
    }
    private val HANN_SQ_1024 = FloatArray(1024) { i -> HANN_1024[i] * HANN_1024[i] }

    private fun spectralDenoise(samples: FloatArray, sampleRate: Int, amount: Float) {
        val n = 1024
        if (samples.size < n * 2) {
            expander(samples, amount)
            return
        }
        val hop = 256
        val window = HANN_1024
        val windowSq = HANN_SQ_1024
        val halfBins = n / 2 + 1
        val frameCount = 1 + (samples.size - n) / hop

        // Pass 1: time-domain windowed RMS per frame (zero FFTs) to identify the quietest 8% frames.
        val rms = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            val start = f * hop
            var energy = 0.0
            for (i in 0 until n) {
                val x = samples[start + i] * window[i]
                energy += x * x
            }
            rms[f] = sqrt(energy / n).toFloat()
        }
        val ranked = rms.copyOf().apply { sort() }
        val noiseCut = ranked[(ranked.size * 0.08f).toInt().coerceIn(0, ranked.lastIndex)]
        val quietLimit = max(noiseCut * 1.05f, 1e-6f).coerceAtMost(0.032f)

        // Pass 2: run forward FFT only on quiet noise-floor frames (~8% of total frames).
        val re = FloatArray(n)
        val im = FloatArray(n)
        val noise = FloatArray(halfBins)
        var noiseFrames = 0
        for (f in 0 until frameCount) {
            if (rms[f] <= quietLimit) {
                val start = f * hop
                for (i in 0 until n) {
                    re[i] = samples[start + i] * window[i]
                    im[i] = 0f
                }
                RealFft.forward(re, im)
                noiseFrames += 1
                for (k in 0 until halfBins) {
                    noise[k] += sqrt(re[k] * re[k] + im[k] * im[k])
                }
            }
        }
        if (noiseFrames == 0) {
            for (k in 0 until halfBins) {
                val hz = k * sampleRate / n.toFloat()
                noise[k] = if (hz > 4_000f) 0.0016f else 0.0007f
            }
            noiseFrames = 1
        }
        val invNoiseFrames = 1f / noiseFrames.toFloat()
        for (k in 0 until halfBins) noise[k] *= invNoiseFrames

        // Pass 3: streaming frame-by-frame spectral gain + 2048-sample circular overlap-add ring.
        // Scaling (re[k], im[k]) directly by the real gain preserves exact phase without any
        // atan2/cos/sin calls and avoids allocating mag[frameCount][513] + phase[frameCount][513].
        val alpha = 1.85f + amount * 3.1f
        val floor = (0.010f - amount * 0.006f).coerceIn(0.0025f, 0.010f)
        val rumbleBins = ((90.0 * n) / sampleRate).toInt().coerceAtLeast(1)
        val hissBin = ((4_200.0 * n) / sampleRate).toInt()
        val airBin = ((7_500.0 * n) / sampleRate).toInt()
        val prevGain = FloatArray(halfBins) { 1f }
        val rawGain = FloatArray(halfBins)

        val ringSize = 2048
        val ringMask = ringSize - 1
        val ringOverlap = FloatArray(ringSize)
        val ringWeight = FloatArray(ringSize)
        var flushedUntil = 0

        for (f in 0 until frameCount) {
            val start = f * hop
            // Any sample before `start` will never be touched by frame `f` or later frames,
            // so we can write completed denoised samples back into `samples` in place.
            while (flushedUntil < start) {
                val slot = flushedUntil and ringMask
                val w = ringWeight[slot]
                if (w > 1e-5f) {
                    samples[flushedUntil] = ringOverlap[slot] / w
                }
                ringOverlap[slot] = 0f
                ringWeight[slot] = 0f
                flushedUntil += 1
            }

            for (i in 0 until n) {
                re[i] = samples[start + i] * window[i]
                im[i] = 0f
            }
            RealFft.forward(re, im)

            val speech = rms[f] / (quietLimit + 1e-8f)
            val frameGate = if (speech < 1.65f) {
                (speech / 1.65f).pow(2.2f + amount * 0.6f).coerceIn(0.04f, 1f)
            } else {
                1f
            }
            for (k in 0 until halfBins) {
                val nMag = noise[k]
                val sMag = sqrt(re[k] * re[k] + im[k] * im[k])
                val binAlpha = when {
                    k >= airBin -> alpha * 1.45f
                    k >= hissBin -> alpha * 1.22f
                    else -> alpha
                }
                var gain = if (sMag > 1e-8f) 1f - binAlpha * nMag / sMag else 0f
                gain = gain.coerceIn(floor, 1f)
                if (k <= rumbleBins) gain *= 0.34f
                if (k >= hissBin) gain *= 1f - amount * 0.22f
                if (k >= airBin) gain *= 1f - amount * 0.18f
                rawGain[k] = (gain * frameGate).coerceIn(0.002f, 1f)
            }
            val lastK = halfBins - 1
            for (k in 0 until halfBins) {
                val g = rawGain[k]
                val smoothed = if (g >= 0.42f) {
                    g
                } else {
                    val adj = when (k) {
                        0 -> 0.75f * g + 0.25f * rawGain[min(1, lastK)]
                        lastK -> 0.75f * g + 0.25f * rawGain[max(0, lastK - 1)]
                        else -> 0.20f * rawGain[k - 1] + 0.60f * g + 0.20f * rawGain[k + 1]
                    }
                    if (f == 0) adj else 0.25f * prevGain[k] + 0.75f * adj
                }
                prevGain[k] = smoothed
                val applied = smoothed.coerceIn(0.002f, 1f)
                re[k] *= applied
                im[k] *= applied
            }
            im[0] = 0f
            im[n / 2] = 0f
            for (k in 1 until n / 2) {
                re[n - k] = re[k]
                im[n - k] = -im[k]
            }
            RealFft.inverse(re, im)
            for (i in 0 until n) {
                val slot = (start + i) and ringMask
                ringOverlap[slot] += re[i] * window[i]
                ringWeight[slot] += windowSq[i]
            }
        }

        val endLimit = ((frameCount - 1) * hop + n).coerceAtMost(samples.size)
        while (flushedUntil < endLimit) {
            val slot = flushedUntil and ringMask
            val w = ringWeight[slot]
            if (w > 1e-5f) {
                samples[flushedUntil] = ringOverlap[slot] / w
            }
            flushedUntil += 1
        }
    }

    private fun expander(samples: FloatArray, amount: Float) {
        gateGaps(samples, amount)
    }

    private fun tameKnocks(samples: FloatArray, sampleRate: Int) {
        val total = samples.size
        if (total < 64) return
        val hole = (sampleRate * 0.048).toInt().coerceAtLeast(8)
        val halfHole = hole / 2
        val ctx = (sampleRate * 0.12).toInt().coerceAtLeast(hole * 2)

        // O(1)-memory sliding dual-window energy tracker instead of DoubleArray(samples.size + 1).
        // Initial window at i = 0: left = [0, 0), right = [min(halfHole, total), min(ctx, total)).
        var leftSum = 0.0
        var rightSum = 0.0
        val initR0 = halfHole.coerceAtMost(total)
        val initR1 = ctx.coerceAtMost(total)
        for (j in initR0 until initR1) {
            val s = samples[j].toDouble()
            rightSum += s * s
        }
        // Snapshot unmodified squared values inside a tiny circular history of size (ctx + 1)
        // so attenuating samples[i] in place never alters leftSum for subsequent indices!
        val histCap = ctx + 2
        val origSqRing = FloatArray(histCap)
        for (i in 0 until total) {
            val cur = samples[i]
            origSqRing[i % histCap] = cur * cur
            val a = abs(cur)
            if (a >= 0.10f) {
                val left0 = (i - ctx).coerceAtLeast(0)
                val left1 = (i - halfHole).coerceAtLeast(0)
                val right0 = (i + halfHole).coerceAtMost(total)
                val right1 = (i + ctx).coerceAtMost(total)
                val count = (left1 - left0) + (right1 - right0)
                if (count >= 32) {
                    val sumEnergy = (leftSum + rightSum).coerceAtLeast(0.0)
                    val local = sqrt(sumEnergy / count).toFloat()
                    if (local < 0.115f) {
                        val compressedMag = 0.06f + 0.05f * (a - 0.10f)
                        samples[i] = cur * (compressedMag / a).coerceIn(0.03f, 0.45f)
                    }
                }
            }
            // Advance i -> i + 1:
            // left window shifts from [max(0, i - ctx), max(0, i - halfHole))
            //                     to [max(0, i + 1 - ctx), max(0, i + 1 - halfHole))
            val addLeftIdx = i - halfHole
            if (addLeftIdx >= 0) {
                leftSum += origSqRing[addLeftIdx % histCap]
            }
            val remLeftIdx = i - ctx
            if (remLeftIdx >= 0) {
                leftSum -= origSqRing[remLeftIdx % histCap]
            }
            // right window shifts from [min(total, i + halfHole), min(total, i + ctx))
            //                      to [min(total, i + 1 + halfHole), min(total, i + 1 + ctx))
            val addRightIdx = i + ctx
            if (addRightIdx < total) {
                val s = samples[addRightIdx].toDouble()
                rightSum += s * s
            }
            val remRightIdx = i + halfHole
            if (remRightIdx < total) {
                val s = samples[remRightIdx].toDouble()
                rightSum -= s * s
            }
        }
    }

    private fun gateGaps(samples: FloatArray, amount: Float) {
        val threshold = (0.0075f + (1f - amount.coerceIn(0f, 1f)) * 0.006f)
        var env = 0f
        var smoothGate = 0.02f
        for (i in samples.indices) {
            val mag = abs(samples[i])
            val attack = if (env < threshold * 1.5f) 0.048f else 0.22f
            env = if (mag > env) env + attack * (mag - env) else env * 0.9968f
            val targetGate = if (env < threshold) {
                (env / threshold).pow(2.4f + amount * 0.9f).coerceIn(0.008f, 1f)
            } else {
                1f
            }
            val gateStep = if (targetGate > smoothGate) 0.20f else 0.04f
            smoothGate += gateStep * (targetGate - smoothGate)
            samples[i] *= smoothGate
        }
    }

    /** After compression/reverb, kill leftover air hiss that makeup gain would otherwise lift. */
    private fun suppressResidualHiss(samples: FloatArray, sampleRate: Int, amount: Float) {
        if (amount < 0.08f || samples.isEmpty()) return
        val airEq = Biquad.highPass(sampleRate, 5_800.0)
        val bodyEq = Biquad.lowPass(sampleRate, 2_400.0)
        var air = 0f
        var body = 0f
        val cut = amount.coerceIn(0f, 1f)
        for (i in samples.indices) {
            val x = samples[i]
            val high = abs(airEq.process(x))
            val low = abs(bodyEq.process(x))
            air = if (high > air) air + 0.18f * (high - air) else air * 0.975f
            body = if (low > body) body + 0.10f * (low - body) else body * 0.992f
            val hissy = air > body * (0.72f - cut * 0.10f) + 0.006f
            val quiet = body < 0.028f
            val reduce = when {
                hissy && quiet -> 1f - cut * 0.88f
                hissy -> 1f - cut * 0.38f
                quiet -> 1f - cut * 0.18f
                else -> 1f
            }
            samples[i] = x * reduce.coerceIn(0.06f, 1f)
        }
    }

    private fun reduceBreaths(samples: FloatArray, sampleRate: Int, amount: Float) {
        val hp = Biquad.highPass(sampleRate, 2500.0)
        var env = 0f
        var hiss = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val air = abs(hp.process(x))
            val mag = abs(x)
            env = if (mag > env) env + 0.08f * (mag - env) else env * 0.995f
            hiss = if (air > hiss) air else hiss * 0.98f
            if (env < 0.045f && hiss > env * (1.8f - amount * 0.4f)) {
                samples[i] = x * (1f - amount * 0.72f)
            }
        }
    }

    private fun deEss(samples: FloatArray, sampleRate: Int, amount: Float) {
        val band = Biquad.bandPass(sampleRate, 6800.0, q = 1.0)
        var ess = 0f
        var body = 0f
        var smoothCut = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val sBand = band.process(x)
            val s = abs(sBand)
            ess = if (s > ess) ess + 0.04f * (s - ess) else ess * 0.992f
            body = if (abs(x) > body) body + 0.02f * (abs(x) - body) else body * 0.996f
            val targetCut = if (ess > body * 0.40f && body > 0.018f) {
                (amount * 0.65f * ((ess / (body + 1e-4f) - 0.40f).coerceIn(0f, 1.4f))).coerceIn(0f, 0.72f)
            } else {
                0f
            }
            smoothCut += 0.03f * (targetCut - smoothCut)
            // Split-band subtraction removes harsh sibilance without ducking warm vocal body
            samples[i] = x - sBand * smoothCut
        }
    }

    private fun applyEq(samples: FloatArray, sampleRate: Int, chain: VocalChain) {
        val tone = chain.tone.coerceIn(-1f, 1f)
        var low = chain.eqLowDb - tone * 2.2f
        var presence = chain.eqPresenceDb + tone * 1.4f
        var air = chain.eqAirDb + tone * 1.1f
        when (chain.preset) {
            VocalPreset.CLOSE -> {
                if (low == 0f) low = -1.5f
                if (presence == 0f) presence = 1.2f
            }
            VocalPreset.STAGE -> {
                if (air == 0f) air = 1.0f
            }
            VocalPreset.RADIO -> {
                if (low == 0f) low = -2.0f
                if (presence == 0f) presence = 2.4f
                if (air == 0f) air = 1.8f
            }
            VocalPreset.BRIGHT -> {
                if (low == 0f) low = -2.2f
                if (presence == 0f) presence = 2.6f
                if (air == 0f) air = 3.0f
            }
            else -> Unit
        }
        val filters = buildList {
            if (abs(low) > 0.05f) add(Biquad.lowShelf(sampleRate, 160.0, low))
            if (abs(presence) > 0.05f) add(Biquad.peak(sampleRate, 2800.0, presence, q = 0.9))
            if (abs(air) > 0.05f) add(Biquad.highShelf(sampleRate, 7500.0, air))
            if (chain.denoise > 0.35f) {
                add(Biquad.highShelf(sampleRate, 9_500.0, -1.1f - chain.denoise * 0.9f))
            }
        }
        if (filters.isEmpty()) return
        for (i in samples.indices) {
            var x = samples[i]
            for (filter in filters) x = filter.process(x)
            samples[i] = x
        }
    }

    private fun compress(samples: FloatArray, sampleRate: Int, amount: Float, rider: Float) {
        val attack = exp(-1.0 / (0.006 * sampleRate)).toFloat()
        val release = exp(-1.0 / (0.080 * sampleRate)).toFloat()
        val threshold = 0.14f
        val ratio = 1.4f + amount * 2.8f
        var env = 0f
        var slow = 0.12f
        val ride = rider.coerceIn(0f, 1f)
        for (i in samples.indices) {
            val mag = abs(samples[i])
            env = if (mag > env) attack * env + (1f - attack) * mag else release * env + (1f - release) * mag
            slow = 0.9996f * slow + 0.0004f * mag
            var gain = 1f
            if (env > threshold && amount > 0.02f) {
                val over = env / threshold
                val compressed = threshold * over.pow(1f / ratio)
                gain = compressed / env
            }
            if (ride > 0.02f && env > 0.05f && slow > 0.04f) {
                val target = 0.12f
                gain *= (1f + ride * (target / slow - 1f).coerceIn(-0.28f, 0.32f))
            }
            samples[i] *= gain
        }
    }

    private fun addDelayAndReverbInPlace(
        samples: FloatArray,
        sampleRate: Int,
        delayAmount: Float,
        reverbAmount: Float,
    ) {
        if (samples.isEmpty()) return
        val useDelay = delayAmount > 0.001f
        val useReverb = reverbAmount > 0.005f
        if (!useDelay && !useReverb) return

        // Circular echo buffer (~168 ms) replaces allocating echo = FloatArray(samples.size).
        val delaySamples = (sampleRate * 0.168).toInt().coerceAtLeast(1)
        val delayMix = delayAmount * 0.32f
        val delayFb = delayAmount * 0.18f
        val echoRing = if (useDelay) FloatArray(delaySamples) else FloatArray(0)
        var echoIdx = 0

        // Circular pre-delay history (~22 ms) eliminates dry = samples.copyOf().
        val preDelay = (sampleRate * 0.022).toInt().coerceAtLeast(1)
        val preRing = if (useReverb) FloatArray(preDelay) else FloatArray(0)
        var preIdx = 0

        val combDelays = intArrayOf(
            (sampleRate * 0.0297).toInt().coerceAtLeast(1),
            (sampleRate * 0.0371).toInt().coerceAtLeast(1),
            (sampleRate * 0.0411).toInt().coerceAtLeast(1),
            (sampleRate * 0.0437).toInt().coerceAtLeast(1),
        )
        val combBuffers = if (useReverb) Array(combDelays.size) { idx -> FloatArray(combDelays[idx]) } else emptyArray()
        val combIndices = IntArray(combDelays.size)
        val combFilterStates = FloatArray(combDelays.size)
        val feedback = (0.48f + reverbAmount * 0.24f).coerceIn(0.42f, 0.74f)
        val damp = 0.32f

        val apDelay1 = (sampleRate * 0.0050).toInt().coerceAtLeast(1)
        val apDelay2 = (sampleRate * 0.0017).toInt().coerceAtLeast(1)
        val apBuf1 = if (useReverb) FloatArray(apDelay1) else FloatArray(0)
        val apBuf2 = if (useReverb) FloatArray(apDelay2) else FloatArray(0)
        var apIdx1 = 0
        var apIdx2 = 0

        val hpMud = Biquad.highPass(sampleRate, 185.0)
        val lpWarm = Biquad.lowPass(sampleRate, 4_200.0)
        val reverbMix = reverbAmount * 0.26f

        for (i in samples.indices) {
            val drySample = samples[i]
            var wetAdd = 0f

            if (useDelay) {
                val delayed = if (i >= delaySamples) echoRing[echoIdx] else 0f
                echoRing[echoIdx] = drySample * 0.15f + delayed * delayFb
                echoIdx += 1
                if (echoIdx >= delaySamples) echoIdx = 0
                wetAdd += delayed * delayMix
            }

            if (useReverb) {
                val preDelayed = if (i >= preDelay) preRing[preIdx] else 0f
                preRing[preIdx] = drySample
                preIdx += 1
                if (preIdx >= preDelay) preIdx = 0

                val input = if (i >= preDelay) hpMud.process(preDelayed) * 0.25f else 0f
                var sum = 0f
                for (c in combDelays.indices) {
                    val buf = combBuffers[c]
                    val idx = combIndices[c]
                    val delayed = buf[idx]
                    val filtered = delayed * (1f - damp) + combFilterStates[c] * damp
                    combFilterStates[c] = filtered
                    buf[idx] = input + filtered * feedback
                    combIndices[c] = if (idx + 1 >= buf.size) 0 else idx + 1
                    sum += delayed
                }
                val bufOut1 = apBuf1[apIdx1]
                val apOut1 = -sum * 0.5f + bufOut1
                apBuf1[apIdx1] = sum + bufOut1 * 0.5f
                apIdx1 = if (apIdx1 + 1 >= apDelay1) 0 else apIdx1 + 1

                val bufOut2 = apBuf2[apIdx2]
                val apOut2 = -apOut1 * 0.5f + bufOut2
                apBuf2[apIdx2] = apOut1 + bufOut2 * 0.5f
                apIdx2 = if (apIdx2 + 1 >= apDelay2) 0 else apIdx2 + 1

                wetAdd += lpWarm.process(apOut2) * reverbMix
            }

            samples[i] = drySample + wetAdd
        }
    }

    fun fadeEnds(samples: FloatArray, sampleRate: Int, fadeInMs: Int, fadeOutMs: Int) {
        val fadeIn = ((sampleRate * fadeInMs) / 1000).coerceIn(1, samples.size)
        val fadeOut = ((sampleRate * fadeOutMs) / 1000).coerceIn(1, samples.size)
        for (i in 0 until fadeIn) {
            samples[i] *= i / fadeIn.toFloat()
        }
        for (i in 0 until fadeOut) {
            val idx = samples.lastIndex - i
            if (idx >= 0) samples[idx] *= i / fadeOut.toFloat()
        }
    }

    fun thicken(samples: FloatArray, sampleRate: Int, amount: Float) {
        val delay = ((sampleRate * 0.016).toInt()).coerceAtLeast(1)
        val shifted = resample(samples, 2.0.pow(-10.0 / 1200.0).toFloat())
        val mix = amount * 0.22f
        for (i in samples.indices) {
            val src = i - delay
            if (src in shifted.indices) {
                samples[i] += shifted[src] * mix
            }
        }
    }

    fun correctPitchToKey(
        samples: FloatArray,
        sampleRate: Int,
        keyName: String?,
        mode: ScaleMode?,
        strength: Float,
        speed: Float = 0.45f,
    ) {
        val hop = (256 + (1f - speed.coerceIn(0f, 1f)) * 512).toInt().coerceIn(256, 768)
        val frame = 1024
        if (samples.size < frame * 2) return
        val scale = MusicalKeys.scaleForKey(keyName, mode)
        val degrees = scale.map { it.hz }.filter { it > 1f }.toFloatArray()
        if (degrees.isEmpty()) return

        val window = HANN_1024
        val slice = FloatArray(frame)
        val ringSize = 2048
        val ringMask = ringSize - 1
        val ringOut = FloatArray(ringSize)
        val ringWeight = FloatArray(ringSize)
        var flushedUntil = 0

        val centsLimit = 28.0 + speed.coerceIn(0f, 1f) * 55.0
        val ratioLimit = 0.03f + speed.coerceIn(0f, 1f) * 0.03f
        val half = frame * 0.5f
        val invLn2 = 1.0 / kotlin.math.ln(2.0)
        var smoothedRatio = 1f
        var pos = 0
        while (pos + frame <= samples.size) {
            while (flushedUntil < pos) {
                val slot = flushedUntil and ringMask
                val w = ringWeight[slot]
                if (w > 1e-4f) {
                    samples[flushedUntil] = ringOut[slot] / w
                }
                ringOut[slot] = 0f
                ringWeight[slot] = 0f
                flushedUntil += 1
            }

            System.arraycopy(samples, pos, slice, 0, frame)
            val hz = VocalSignalAnalyzer.detectPitchHz(slice, frame, sampleRate)
            var targetRatio = 1f
            if (hz > 70f) {
                val target = nearestDegreeHz(hz, degrees)
                val cents = (1200.0 * kotlin.math.ln((hz / target).toDouble()) * invLn2)
                    .coerceIn(-centsLimit, centsLimit)
                val correctCents = -cents * strength.coerceIn(0f, 1f)
                targetRatio = 2.0.pow(correctCents / 1200.0).toFloat().coerceIn(1f - ratioLimit, 1f + ratioLimit)
            }
            smoothedRatio = 0.65f * smoothedRatio + 0.35f * targetRatio
            for (i in 0 until frame) {
                val slot = (pos + i) and ringMask
                val srcPos = ((i - half) * smoothedRatio + half).coerceIn(0f, (frame - 1).toFloat())
                val idx0 = srcPos.toInt().coerceIn(0, frame - 1)
                val idx1 = (idx0 + 1).coerceAtMost(frame - 1)
                val frac = srcPos - idx0
                val interp = slice[idx0] * (1f - frac) + slice[idx1] * frac
                val w = window[i]
                ringOut[slot] += interp * w
                ringWeight[slot] += w
            }
            pos += hop
        }
        val endLimit = (pos - hop + frame).coerceIn(0, samples.size)
        while (flushedUntil < endLimit) {
            val slot = flushedUntil and ringMask
            val w = ringWeight[slot]
            if (w > 1e-4f) {
                samples[flushedUntil] = ringOut[slot] / w
            }
            flushedUntil += 1
        }
    }

    fun finishMasterStereo(
        left: FloatArray,
        right: FloatArray,
        targetLufs: Float = -14f,
        truePeakDbtp: Float = -1f,
    ) {
        val n = min(left.size, right.size)
        if (n <= 0) return
        var sumSq = 0.0
        var voicedSq = 0.0
        var voiced = 0
        var peak = 0f
        for (i in 0 until n) {
            val l = abs(left[i])
            val r = abs(right[i])
            if (l > peak) peak = l
            if (r > peak) peak = r
            val energy = left[i] * left[i] + right[i] * right[i]
            sumSq += energy
            if ((l + r) * 0.5f > 0.028f) {
                voicedSq += energy
                voiced += 1
            }
        }
        val rms = if (voiced > n / 20) {
            sqrt(voicedSq / (voiced * 2.0)).toFloat()
        } else {
            sqrt(sumSq / (n * 2.0)).toFloat()
        }
        if (rms < 1e-6f) return
        val targetRms = 10.0.pow(targetLufs / 20.0).toFloat().coerceIn(0.06f, 0.28f)
        val ceiling = 10.0.pow(truePeakDbtp / 20.0).toFloat().coerceIn(0.68f, 0.97f)
        val headroom = (ceiling / peak.coerceAtLeast(1e-6f)).coerceAtLeast(0.22f)
        val loudnessGain = (targetRms / rms).coerceIn(0.35f, min(1.18f, headroom))
        val peakAfter = (peak * loudnessGain).coerceAtLeast(1e-6f)
        val scale = if (peakAfter > ceiling) ceiling / peakAfter else loudnessGain
        for (i in 0 until n) {
            left[i] = softLimitSample(left[i] * scale, ceiling)
            right[i] = softLimitSample(right[i] * scale, ceiling)
        }
    }

    private fun fastTanhPos(x: Float): Float {
        if (x >= 3f) return 1f
        val x2 = x * x
        return x * (27f + x2) / (27f + 9f * x2)
    }

    private fun softLimitSample(sample: Float, ceiling: Float): Float {
        val knee = ceiling * 0.90f
        val mag = abs(sample)
        if (mag <= knee) return sample
        val sign = if (sample >= 0f) 1f else -1f
        val span = (ceiling - knee).coerceAtLeast(1e-4f)
        val compressed = knee + span * fastTanhPos((mag - knee) / span)
        return (sign * compressed).coerceIn(-ceiling, ceiling)
    }

    private fun nearestDegreeHz(hz: Float, degrees: FloatArray): Float {
        if (degrees.isEmpty()) return hz
        var best = degrees[0]
        var bestRatioDiff = Double.MAX_VALUE
        var octave = 0.25f
        while (octave <= 8f) {
            for (degree in degrees) {
                val candidate = degree * octave
                // Minimize |ln(hz / candidate)| without calling ln() in the inner loop:
                // since both hz > 0 and candidate > 0, max(a/b, b/a) is strictly monotonic with |ln(a/b)|!
                val ratio = if (hz >= candidate) (hz / candidate).toDouble() else (candidate / hz).toDouble()
                if (ratio < bestRatioDiff) {
                    bestRatioDiff = ratio
                    best = candidate
                }
            }
            octave *= 2f
        }
        return best
    }

    private fun resample(input: FloatArray, rate: Float): FloatArray {
        val safe = rate.coerceIn(0.5f, 2.0f)
        if (abs(safe - 1f) < 0.0008f) return input
        val outFrames = (input.size / safe).toInt().coerceAtLeast(1)
        val output = FloatArray(outFrames)
        for (i in 0 until outFrames) {
            val srcPos = i * safe
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, input.lastIndex)
            val frac = srcPos - idx0
            output[i] = input[idx0] * (1f - frac) + input[idx1] * frac
        }
        return output
    }
}

private class Biquad(
    private val b0: Float,
    private val b1: Float,
    private val b2: Float,
    private val a1: Float,
    private val a2: Float,
) {
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    fun process(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = x
        y2 = y1
        y1 = y
        return y
    }

    companion object {
        fun highPass(sampleRate: Int, cutoffHz: Double, q: Double = 0.707): Biquad {
            val w = 2.0 * PI * cutoffHz / sampleRate
            val a = sin(w) / (2.0 * q)
            val cosw = cos(w)
            val b0 = ((1.0 + cosw) / 2.0)
            val b1 = -(1.0 + cosw)
            val b2 = ((1.0 + cosw) / 2.0)
            val a0 = 1.0 + a
            val a1 = -2.0 * cosw
            val a2 = 1.0 - a
            return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }

        fun lowPass(sampleRate: Int, cutoffHz: Double, q: Double = 0.707): Biquad {
            val w = 2.0 * PI * cutoffHz / sampleRate
            val a = sin(w) / (2.0 * q)
            val cosw = cos(w)
            val b0 = (1.0 - cosw) / 2.0
            val b1 = 1.0 - cosw
            val b2 = (1.0 - cosw) / 2.0
            val a0 = 1.0 + a
            val a1 = -2.0 * cosw
            val a2 = 1.0 - a
            return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }

        fun lowShelf(sampleRate: Int, cutoffHz: Double, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w = 2.0 * PI * cutoffHz / sampleRate
            val cosw = cos(w)
            val sinw = sin(w)
            val sqrtA = sqrt(a)
            val s = sinw * sqrt(2.0) / 2.0 * sqrtA
            val b0 = a * ((a + 1) - (a - 1) * cosw + 2 * s)
            val b1 = 2 * a * ((a - 1) - (a + 1) * cosw)
            val b2 = a * ((a + 1) - (a - 1) * cosw - 2 * s)
            val a0 = (a + 1) + (a - 1) * cosw + 2 * s
            val a1 = -2 * ((a - 1) + (a + 1) * cosw)
            val a2 = (a + 1) + (a - 1) * cosw - 2 * s
            return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }

        fun highShelf(sampleRate: Int, cutoffHz: Double, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w = 2.0 * PI * cutoffHz / sampleRate
            val cosw = cos(w)
            val sinw = sin(w)
            val sqrtA = sqrt(a)
            val s = sinw * sqrt(2.0) / 2.0 * sqrtA
            val b0 = a * ((a + 1) + (a - 1) * cosw + 2 * s)
            val b1 = -2 * a * ((a - 1) + (a + 1) * cosw)
            val b2 = a * ((a + 1) + (a - 1) * cosw - 2 * s)
            val a0 = (a + 1) - (a - 1) * cosw + 2 * s
            val a1 = 2 * ((a - 1) - (a + 1) * cosw)
            val a2 = (a + 1) - (a - 1) * cosw - 2 * s
            return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }

        fun peak(sampleRate: Int, cutoffHz: Double, gainDb: Float, q: Double): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w = 2.0 * PI * cutoffHz / sampleRate
            val cosw = cos(w)
            val alpha = sin(w) / (2.0 * q)
            val b0 = 1 + alpha * a
            val b1 = -2 * cosw
            val b2 = 1 - alpha * a
            val a0 = 1 + alpha / a
            val a1 = -2 * cosw
            val a2 = 1 - alpha / a
            return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }

        fun bandPass(sampleRate: Int, cutoffHz: Double, q: Double): Biquad {
            val w = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w) / (2.0 * q)
            val cosw = cos(w)
            val b0 = alpha
            val b1 = 0.0
            val b2 = -alpha
            val a0 = 1 + alpha
            val a1 = -2 * cosw
            val a2 = 1 - alpha
            return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }
    }
}
