package com.swaralab.domain.audio

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * In-place radix-2 Cooley-Tukey FFT with cached bit-reversal and twiddle tables
 * per frame length (e.g. N = 1024 / 2048), eliminating repeated trig and bit-reversal loops.
 */
internal object RealFft {
    private class Plan(val n: Int) {
        val bitRev = IntArray(n)
        val stageHalf = IntArray(16)
        val cosFwd: Array<FloatArray>
        val sinFwd: Array<FloatArray>
        val stages: Int

        init {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                bitRev[i] = j
            }
            var count = 0
            var len = 2
            while (len <= n) {
                stageHalf[count] = len shr 1
                count += 1
                len = len shl 1
            }
            stages = count
            cosFwd = Array(stages) { s ->
                val half = stageHalf[s]
                val angStep = -PI / half
                FloatArray(half) { k -> cos(angStep * k).toFloat() }
            }
            sinFwd = Array(stages) { s ->
                val half = stageHalf[s]
                val angStep = -PI / half
                FloatArray(half) { k -> sin(angStep * k).toFloat() }
            }
        }
    }

    private val plans = ConcurrentHashMap<Int, Plan>(4)

    private fun planFor(n: Int): Plan = plans.getOrPut(n) { Plan(n) }

    fun forward(re: FloatArray, im: FloatArray) = transform(re, im, inverse = false)

    fun inverse(re: FloatArray, im: FloatArray) = transform(re, im, inverse = true)

    private fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        if (n <= 1) return
        val plan = planFor(n)
        val rev = plan.bitRev
        for (i in 1 until n) {
            val j = rev[i]
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        val sign = if (inverse) -1f else 1f
        for (s in 0 until plan.stages) {
            val half = plan.stageHalf[s]
            val len = half shl 1
            val cosTab = plan.cosFwd[s]
            val sinTab = plan.sinFwd[s]
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val wRe = cosTab[k]
                    val wIm = sinTab[k] * sign
                    val idxA = i + k
                    val idxB = idxA + half
                    val ur = re[idxA]
                    val ui = im[idxA]
                    val br = re[idxB]
                    val bi = im[idxB]
                    val vr = br * wRe - bi * wIm
                    val vi = br * wIm + bi * wRe
                    re[idxA] = ur + vr
                    im[idxA] = ui + vi
                    re[idxB] = ur - vr
                    im[idxB] = ui - vi
                }
                i += len
            }
        }
        if (inverse) {
            val scale = 1f / n
            for (i in 0 until n) {
                re[i] *= scale
                im[i] *= scale
            }
        }
    }
}
