package com.vietreader.tts.data.tts.vieneu

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Pure-Kotlin reader for NumPy `.npz` archives (`vieneu_v3_heads.npz`).
 * Streams IEEE-754 float16/float32/float64 `.npy` entries directly into `FloatArray`
 * without double-buffering tens of megabytes on the heap.
 */
object NpyNpzReader {

    data class NpyArray(
        val shape: IntArray,
        val data: FloatArray
    )

    private val shapeRegex = Regex("'shape'\\s*:\\s*\\(([^)]*)\\)")
    private val descrRegex = Regex("'descr'\\s*:\\s*'([^']+)'")
    private val fortranRegex = Regex("'fortran_order'\\s*:\\s*(True|False)")
    private const val MAX_ELEMENTS = 128L * 1024L * 1024L

    fun readNpz(file: File, requiredKeys: Set<String>? = null): Map<String, NpyArray> {
        if (!file.exists() || !file.isFile) {
            throw IOException("Missing NPZ file: ${file.absolutePath}")
        }
        val result = LinkedHashMap<String, NpyArray>()
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory || !entry.name.endsWith(".npy")) continue
                val key = entry.name.removeSuffix(".npy")
                if (requiredKeys != null && key !in requiredKeys) continue
                zip.getInputStream(entry).use { raw ->
                    BufferedInputStream(raw, 64 * 1024).use { bis ->
                        result[key] = readNpy(bis, key)
                    }
                }
            }
        }
        return result
    }

    fun readNpy(input: InputStream, nameForError: String = "array"): NpyArray {
        val dis = DataInputStream(input)
        val magic = ByteArray(6)
        dis.readFully(magic)
        if (magic[0] != 0x93.toByte() ||
            magic[1] != 'N'.code.toByte() ||
            magic[2] != 'U'.code.toByte() ||
            magic[3] != 'M'.code.toByte() ||
            magic[4] != 'P'.code.toByte() ||
            magic[5] != 'Y'.code.toByte()
        ) {
            throw IOException("Invalid NPY magic header for $nameForError")
        }

        val major = dis.readUnsignedByte()
        dis.readUnsignedByte() // minor
        val headerLen = when (major) {
            1 -> {
                val b0 = dis.readUnsignedByte()
                val b1 = dis.readUnsignedByte()
                b0 or (b1 shl 8)
            }
            2, 3 -> {
                val lenBytes = ByteArray(4)
                dis.readFully(lenBytes)
                ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).int
            }
            else -> throw IOException("Unsupported NPY version $major for $nameForError")
        }
        if (headerLen <= 0 || headerLen > 1024 * 1024) {
            throw IOException("Invalid NPY header length $headerLen for $nameForError")
        }

        val headerBytes = ByteArray(headerLen)
        dis.readFully(headerBytes)
        val header = String(headerBytes, Charsets.UTF_8)

        val descr = descrRegex.find(header)?.groupValues?.get(1)
            ?: throw IOException("Missing NPY descr in $nameForError: $header")
        val fortran = fortranRegex.find(header)?.groupValues?.get(1) == "True"
        if (fortran) {
            throw IOException("Fortran-order NPY arrays are not supported ($nameForError)")
        }

        val shapeStr = shapeRegex.find(header)?.groupValues?.get(1)
            ?: throw IOException("Missing NPY shape in $nameForError: $header")
        val shape = shapeStr
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { dimStr ->
                dimStr.toIntOrNull() ?: throw IOException("Invalid NPY dimension '$dimStr' for $nameForError")
            }
            .toIntArray()

        var totalElementsLong = 1L
        for (dim in shape) {
            if (dim < 0) {
                throw IOException("Negative NPY dimension ($dim) for $nameForError")
            }
            if (dim == 0) {
                totalElementsLong = 0L
                break
            }
            if (totalElementsLong > MAX_ELEMENTS / dim.toLong()) {
                throw IOException("NPY array exceeds element limit ($MAX_ELEMENTS) for $nameForError")
            }
            totalElementsLong *= dim.toLong()
        }
        val totalElements = totalElementsLong.toInt()
        val data = FloatArray(totalElements)

        when (descr) {
            "<f4", "|f4" -> readFloat32Array(dis, data)
            "<f2" -> readFloat16Array(dis, data)
            "<f8" -> readFloat64Array(dis, data)
            else -> throw IOException("Unsupported NPY dtype '$descr' for $nameForError")
        }

        return NpyArray(shape = shape, data = data)
    }

    private fun readFloat32Array(dis: DataInputStream, dst: FloatArray) {
        val chunkFloats = 16 * 1024
        val buf = ByteArray(chunkFloats * 4)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        while (offset < dst.size) {
            val count = minOf(chunkFloats, dst.size - offset)
            readExact(dis, buf, count * 4)
            bb.position(0)
            for (i in 0 until count) {
                dst[offset + i] = bb.float
            }
            offset += count
        }
    }

    private fun readFloat16Array(dis: DataInputStream, dst: FloatArray) {
        val chunk = 16 * 1024
        val buf = ByteArray(chunk * 2)
        var offset = 0
        while (offset < dst.size) {
            val count = minOf(chunk, dst.size - offset)
            readExact(dis, buf, count * 2)
            for (i in 0 until count) {
                val lo = buf[i * 2].toInt() and 0xFF
                val hi = buf[i * 2 + 1].toInt() and 0xFF
                dst[offset + i] = halfBitsToFloat((hi shl 8) or lo)
            }
            offset += count
        }
    }

    private fun readFloat64Array(dis: DataInputStream, dst: FloatArray) {
        val chunk = 8 * 1024
        val buf = ByteArray(chunk * 8)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        while (offset < dst.size) {
            val count = minOf(chunk, dst.size - offset)
            readExact(dis, buf, count * 8)
            bb.position(0)
            for (i in 0 until count) {
                dst[offset + i] = bb.double.toFloat()
            }
            offset += count
        }
    }

    private fun readExact(input: InputStream, buf: ByteArray, length: Int) {
        var total = 0
        while (total < length) {
            val read = input.read(buf, total, length - total)
            if (read < 0) throw EOFException("Unexpected EOF reading NPY payload ($total / $length)")
            total += read
        }
    }

    /**
     * Converts an IEEE-754 binary16 (half-precision float) bit pattern to IEEE-754 float32.
     */
    internal fun halfBitsToFloat(hbits: Int): Float {
        var mant = hbits and 0x03FF
        var exp = hbits and 0x7C00
        if (exp == 0x7C00) {
            exp = 0x3FC00
        } else if (exp != 0) {
            exp += 0x1C000
        } else if (mant != 0) {
            exp = 0x1C400
            do {
                mant = mant shl 1
                exp -= 0x400
            } while ((mant and 0x400) == 0)
            mant = mant and 0x3FF
        }
        val bits = ((hbits and 0x8000) shl 16) or ((exp or mant) shl 13)
        return java.lang.Float.intBitsToFloat(bits)
    }
}
