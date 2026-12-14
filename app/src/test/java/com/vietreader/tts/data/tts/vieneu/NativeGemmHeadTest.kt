package com.vietreader.tts.data.tts.vieneu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeGemmHeadTest {

    @Test
    fun buildsValidGemmTransBOnnxModelProto() {
        val modelBytes = NativeGemmHead.buildGemmTransBOnnxModel()
        assertTrue("Expected non-trivial ONNX ModelProto bytes", modelBytes.size > 50)

        // Field 1 (ir_version), varint = 8 -> 0x08 0x08
        assertEquals(0x08, modelBytes[0].toInt() and 0xFF)
        assertEquals(0x08, modelBytes[1].toInt() and 0xFF)

        val ascii = String(modelBytes, Charsets.UTF_8)
        assertTrue("Expected Gemm op_type", ascii.contains("Gemm"))
        assertTrue("Expected transB attribute", ascii.contains("transB"))
        assertTrue("Expected graph inputs/outputs A, B, Y", ascii.contains("A") && ascii.contains("B") && ascii.contains("Y"))
    }

    @Test
    fun buildsValidQuantizedInt8HeadOnnxModelProto() {
        val hiddenSize = 4
        val outDim = 3
        val weights = floatArrayOf(
            0.5f, -0.25f, 1.0f, 0.0f,
            -2.0f, 1.0f, -0.5f, 0.25f,
            0.0f, 0.0f, 0.0f, 0.0f
        )
        val modelBytes = NativeGemmHead.buildQuantizedInt8HeadOnnxModel(
            weightsRowMajor = weights,
            offset = 0,
            outDim = outDim,
            hiddenSize = hiddenSize
        )
        assertTrue("Expected non-trivial INT8 ONNX ModelProto", modelBytes.size > 120)
        assertEquals(0x08, modelBytes[0].toInt() and 0xFF)
        assertEquals(0x08, modelBytes[1].toInt() and 0xFF)

        val ascii = String(modelBytes, Charsets.ISO_8859_1)
        assertTrue("Expected DynamicQuantizeLinear op", ascii.contains("DynamicQuantizeLinear"))
        assertTrue("Expected MatMulInteger op", ascii.contains("MatMulInteger"))
        assertTrue("Expected Cast op", ascii.contains("Cast"))
        assertTrue("Expected Mul op", ascii.contains("Mul"))
        assertTrue("Expected static initializers B_q, B_zp, B_scale", ascii.contains("B_q") && ascii.contains("B_zp") && ascii.contains("B_scale"))
    }
}
