package com.vietreader.tts.data.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class PcmDspProcessorTest {

    @Test
    fun computeRms_handlesEmptyAndConstantSignals() {
        assertEquals(0f, PcmDspProcessor.computeRms(FloatArray(0)), 1e-6f)
        assertEquals(0.5f, PcmDspProcessor.computeRms(floatArrayOf(0.5f, -0.5f, 0.5f, -0.5f)), 1e-5f)
    }

    @Test
    fun resampleLinear_scalesLengthProportionally() {
        val input = FloatArray(100) { idx -> idx / 100f }
        val upsampled = PcmDspProcessor.resampleLinear(input, srcRate = 16_000, dstRate = 32_000)
        assertEquals(200, upsampled.size)
        assertEquals(0f, upsampled.first(), 1e-4f)
        assertEquals(input.last(), upsampled.last(), 0.02f)
    }

    @Test
    fun applyEdgeFade_attenuatesLeadingAndTrailingSamplesSymmetrically() {
        val samples = FloatArray(20) { 1.0f }
        PcmDspProcessor.applyEdgeFade(samples, fadeSamples = 5)
        assertEquals(0f, samples[0], 1e-6f)
        assertEquals(0f, samples[19], 1e-6f)
        assertEquals(0.4f, samples[2], 1e-5f)
        assertEquals(0.4f, samples[17], 1e-5f)
        assertEquals(1.0f, samples[10], 1e-6f)
    }
}
