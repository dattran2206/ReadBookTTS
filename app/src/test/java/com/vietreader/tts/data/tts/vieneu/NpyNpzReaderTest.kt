package com.vietreader.tts.data.tts.vieneu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NpyNpzReaderTest {

    @Test
    fun readsFloat32AndFloat16NpyFromNpzArchive() {
        val tempFile = File.createTempFile("test_heads", ".npz")
        tempFile.deleteOnExit()

        ZipOutputStream(tempFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("vec_f32.npy"))
            zos.write(buildNpy("<f4", intArrayOf(2, 2), floatArrayOf(1.5f, -2.25f, 3.0f, 0.5f), isFloat16 = false))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("vec_f16.npy"))
            zos.write(buildNpy("<f2", intArrayOf(3), floatArrayOf(0.5f, -1.0f, 4.0f), isFloat16 = true))
            zos.closeEntry()
        }

        val arrays = NpyNpzReader.readNpz(tempFile)
        assertEquals(2, arrays.size)

        val f32 = arrays.getValue("vec_f32")
        assertTrue(intArrayOf(2, 2).contentEquals(f32.shape))
        assertEquals(4, f32.data.size)
        assertEquals(1.5f, f32.data[0], 1e-6f)
        assertEquals(-2.25f, f32.data[1], 1e-6f)
        assertEquals(3.0f, f32.data[2], 1e-6f)
        assertEquals(0.5f, f32.data[3], 1e-6f)

        val f16 = arrays.getValue("vec_f16")
        assertTrue(intArrayOf(3).contentEquals(f16.shape))
        assertEquals(3, f16.data.size)
        assertEquals(0.5f, f16.data[0], 1e-3f)
        assertEquals(-1.0f, f16.data[1], 1e-3f)
        assertEquals(4.0f, f16.data[2], 1e-3f)
    }

    @Test(expected = IOException::class)
    fun rejectsNegativeDimensionInNpyHeader() {
        val npy = buildRawHeaderOnlyNpy("{'descr': '<f4', 'fortran_order': False, 'shape': (-4, 2), }\n")
        NpyNpzReader.readNpy(ByteArrayInputStream(npy), "neg_test")
    }

    @Test(expected = IOException::class)
    fun rejectsOverflowingShapeInNpyHeader() {
        val npy = buildRawHeaderOnlyNpy("{'descr': '<f4', 'fortran_order': False, 'shape': (1000000, 1000000), }\n")
        NpyNpzReader.readNpy(ByteArrayInputStream(npy), "overflow_test")
    }

    private fun buildRawHeaderOnlyNpy(headerStr: String): ByteArray {
        val headerBytes = headerStr.toByteArray(Charsets.UTF_8)
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { dos ->
            dos.write(byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte()))
            dos.writeByte(1)
            dos.writeByte(0)
            val lenLe = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(headerBytes.size.toShort()).array()
            dos.write(lenLe)
            dos.write(headerBytes)
        }
        return baos.toByteArray()
    }

    private fun buildNpy(descr: String, shape: IntArray, values: FloatArray, isFloat16: Boolean): ByteArray {
        val shapeTuple = if (shape.size == 1) "${shape[0]}," else shape.joinToString(", ")
        val headerBase = "{'descr': '$descr', 'fortran_order': False, 'shape': ($shapeTuple), }"
        val rawHeaderLen = headerBase.toByteArray(Charsets.UTF_8).size + 1
        val pad = (16 - ((10 + rawHeaderLen) % 16)) % 16
        val headerStr = headerBase + " ".repeat(pad) + "\n"
        val headerBytes = headerStr.toByteArray(Charsets.UTF_8)

        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { dos ->
            dos.write(byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte()))
            dos.writeByte(1)
            dos.writeByte(0)
            val lenLe = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(headerBytes.size.toShort()).array()
            dos.write(lenLe)
            dos.write(headerBytes)

            val payload = ByteBuffer.allocate(values.size * (if (isFloat16) 2 else 4)).order(ByteOrder.LITTLE_ENDIAN)
            for (v in values) {
                if (isFloat16) {
                    payload.putShort(floatToHalfBits(v).toShort())
                } else {
                    payload.putFloat(v)
                }
            }
            dos.write(payload.array())
        }
        return baos.toByteArray()
    }

    private fun floatToHalfBits(value: Float): Int {
        val fbits = java.lang.Float.floatToIntBits(value)
        val sign = (fbits ushr 16) and 0x8000
        var valBits = (fbits and 0x7FFFFFFF) + 0x1000
        if (valBits >= 0x47800000) {
            return sign or 0x7C00
        }
        if (valBits < 0x38800000) {
            return sign
        }
        return sign or ((valBits - 0x38000000) ushr 13)
    }
}
