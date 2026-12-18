package com.vietreader.tts.data.tts

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin PCM DSP helpers shared across offline TTS synthesis engines.
 */
object PcmDspProcessor {

    fun computeRms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in samples) {
            sumSq += s * s
        }
        return sqrt(sumSq / samples.size).toFloat()
    }

    fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate == dstRate || srcRate <= 0 || dstRate <= 0) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (input.size / ratio).roundToInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val lastIdx = input.lastIndex
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = (pos - idx0).toFloat()
            out[i] = input[idx0] + (input[idx1] - input[idx0]) * frac
        }
        return out
    }

    fun applyEdgeFade(samples: FloatArray, fadeSamples: Int) {
        val fade = minOf(fadeSamples, samples.size / 2)
        if (fade <= 1) return
        for (i in 0 until fade) {
            val gain = i.toFloat() / fade.toFloat()
            samples[i] *= gain
            samples[samples.lastIndex - i] *= gain
        }
    }
}
