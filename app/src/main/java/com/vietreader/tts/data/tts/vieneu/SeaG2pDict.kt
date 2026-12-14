package com.vietreader.tts.data.tts.vieneu

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Memory-mapped reader for the `sea_g2p.bin` ("SEAP" v1/v2) bilingual phoneme dictionary.
 * Mirrors `pnnbao97/sea-g2p/src/core/dict.rs` bit-for-bit using unsigned UTF-8 byte comparisons
 * for binary search parity with Rust `str::cmp`.
 */
class SeaG2pDict(file: File) : Closeable {

    private val raf: RandomAccessFile
    private val channel: FileChannel
    private val mmap: MappedByteBuffer
    private val fileSize: Int

    private val stringCount: Int
    private val mergedCount: Int
    private val commonCount: Int
    private val stringOffsetsPos: Int
    private val mergedPos: Int
    private val commonPos: Int
    private val stringBase: Int

    init {
        if (!file.exists() || !file.isFile || file.length() < 32L) {
            throw IOException("Invalid SEAP dictionary file: ${file.absolutePath}")
        }
        if (file.length() > Int.MAX_VALUE.toLong()) {
            throw IOException("SEAP dictionary exceeds 2GB MappedByteBuffer limit")
        }

        raf = RandomAccessFile(file, "r")
        var initialized = false
        try {
            channel = raf.channel
            fileSize = file.length().toInt()
            mmap = channel.map(FileChannel.MapMode.READ_ONLY, 0L, fileSize.toLong()).apply {
                order(ByteOrder.LITTLE_ENDIAN)
            }

            val magic = ByteArray(4)
            for (i in 0 until 4) {
                magic[i] = mmap.get(i)
            }
            if (magic[0] != 'S'.code.toByte() ||
                magic[1] != 'E'.code.toByte() ||
                magic[2] != 'A'.code.toByte() ||
                magic[3] != 'P'.code.toByte()
            ) {
                throw IOException("Invalid SEAP magic header in ${file.name}")
            }

            val version = getUInt32LE(4)
            stringCount = getUInt32LE(8)
            mergedCount = getUInt32LE(12)
            commonCount = getUInt32LE(16)
            stringOffsetsPos = getUInt32LE(20)
            mergedPos = getUInt32LE(24)
            commonPos = getUInt32LE(28)

            if (version >= 2) {
                if (fileSize < 48) {
                    throw IOException("Truncated SEAP v2 header")
                }
                stringBase = 48
            } else {
                stringBase = 32
            }

            validateTableBounds(
                count = stringCount,
                tablePos = stringOffsetsPos,
                entryBytes = 4L,
                tableName = "stringOffsets"
            )
            validateTableBounds(
                count = mergedCount,
                tablePos = mergedPos,
                entryBytes = 8L,
                tableName = "merged"
            )
            validateTableBounds(
                count = commonCount,
                tablePos = commonPos,
                entryBytes = 12L,
                tableName = "common"
            )
            initialized = true
        } finally {
            if (!initialized) {
                runCatching { raf.close() }
            }
        }
    }

    private fun validateTableBounds(count: Int, tablePos: Int, entryBytes: Long, tableName: String) {
        if (count < 0 || tablePos < stringBase) {
            throw IOException("Invalid SEAP $tableName header: count=$count, pos=$tablePos")
        }
        val endOffset = tablePos.toLong() + count.toLong() * entryBytes
        if (endOffset > fileSize.toLong()) {
            throw IOException("SEAP $tableName table exceeds file size ($endOffset > $fileSize)")
        }
    }

    private fun getUInt32LE(pos: Int): Int {
        // Explicit little-endian read independent of ByteBuffer position
        val b0 = mmap.get(pos).toInt() and 0xFF
        val b1 = mmap.get(pos + 1).toInt() and 0xFF
        val b2 = mmap.get(pos + 2).toInt() and 0xFF
        val b3 = mmap.get(pos + 3).toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun getString(id: Int): String {
        if (id < 0 || id >= stringCount) return ""
        val offPtr = stringOffsetsPos + id * 4
        if (offPtr + 4 > fileSize) return ""
        val offset = getUInt32LE(offPtr)
        val start = stringBase + offset
        if (start < 0 || start >= fileSize) return ""
        var end = start
        while (end < fileSize && mmap.get(end) != 0.toByte()) {
            end++
        }
        val len = end - start
        if (len <= 0) return ""
        val bytes = ByteArray(len)
        for (i in 0 until len) {
            bytes[i] = mmap.get(start + i)
        }
        return String(bytes, Charsets.UTF_8)
    }

    /**
     * Compares string stored at [id] directly against [targetUtf8] using unsigned UTF-8 byte order
     * (matching Rust `str::cmp`) without allocating intermediate `String`s during binary search.
     */
    private fun compareStringIdToUtf8(id: Int, targetUtf8: ByteArray): Int {
        if (id < 0 || id >= stringCount) return -1
        val offPtr = stringOffsetsPos + id * 4
        if (offPtr < stringOffsetsPos || offPtr + 4 > fileSize) return -1
        val offset = getUInt32LE(offPtr)
        if (offset < 0) return -1
        val start = stringBase + offset
        if (start < stringBase || start >= fileSize) return -1
        var i = 0
        while (true) {
            val pos = start + i
            val b = if (pos < fileSize) mmap.get(pos).toInt() and 0xFF else 0
            val atEndCurrent = (b == 0)
            val atEndTarget = (i >= targetUtf8.size)
            if (atEndCurrent && atEndTarget) return 0
            if (atEndCurrent) return -1
            if (atEndTarget) return 1
            val tb = targetUtf8[i].toInt() and 0xFF
            if (b != tb) return b - tb
            i++
        }
    }

    fun lookupMerged(word: String): String? {
        val targetUtf8 = word.toByteArray(Charsets.UTF_8)
        var low = 0
        var high = mergedCount - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val ptr = mergedPos + mid * 8
            val wordId = getUInt32LE(ptr)
            val cmp = compareStringIdToUtf8(wordId, targetUtf8)
            when {
                cmp == 0 -> {
                    val phoneId = getUInt32LE(ptr + 4)
                    return getString(phoneId)
                }
                cmp < 0 -> low = mid + 1
                else -> high = mid - 1
            }
        }
        return null
    }

    fun lookupCommon(word: String): Pair<String, String>? {
        val targetUtf8 = word.toByteArray(Charsets.UTF_8)
        var low = 0
        var high = commonCount - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val ptr = commonPos + mid * 12
            val wordId = getUInt32LE(ptr)
            val cmp = compareStringIdToUtf8(wordId, targetUtf8)
            when {
                cmp == 0 -> {
                    val viId = getUInt32LE(ptr + 4)
                    val enId = getUInt32LE(ptr + 8)
                    return getString(viId) to getString(enId)
                }
                cmp < 0 -> low = mid + 1
                else -> high = mid - 1
            }
        }
        return null
    }

    fun hasEnglish(word: String): Boolean {
        val merged = lookupMerged(word)
        if (merged != null && merged.startsWith("<en>")) return true
        return lookupCommon(word) != null
    }

    override fun close() {
        runCatching { channel.close() }
        runCatching { raf.close() }
    }
}
