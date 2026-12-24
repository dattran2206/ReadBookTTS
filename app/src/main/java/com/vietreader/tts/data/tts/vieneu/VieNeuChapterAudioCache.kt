package com.vietreader.tts.data.tts.vieneu

import android.util.Log
import com.vietreader.tts.domain.model.VieNeuCacheRetentionPolicy
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Persistent disk cache storing pre-rendered VieNeu-TTS chapter sentences as 24 kHz mono PCM16.
 *
 * Uses atomic `.tmp -> renameTo` writes, SHA-256 safe directory names with canonical-path guards,
 * text-hash cache keys (automatically invalidating when pronunciation rules change), and LRU
 * chapter eviction capped at [maxCacheBytes].
 */
class VieNeuChapterAudioCache(
    private val cacheRootDir: File,
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES
) {

    companion object {
        private const val TAG = "VieNeuChapterAudioCache"
        const val CACHE_SAMPLE_RATE = 24_000
        const val DEFAULT_MAX_CACHE_BYTES = 250L * 1024L * 1024L
        const val CACHE_FORMAT_VERSION = "v1"
        private const val MAX_CACHE_FILE_BYTES = 32L * 1024L * 1024L

        private val FIR_TAPS = floatArrayOf(0.0625f, 0.25f, 0.375f, 0.25f, 0.0625f)

        internal fun sha256Hex(input: String, length: Int): String {
            return sha256Hex(MessageDigest.getInstance("SHA-256"), input, length)
        }

        internal fun sha256Hex(digest: MessageDigest, input: String, length: Int): String {
            digest.reset()
            val bytes = digest.digest(input.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(length)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append(Character.forDigit(v ushr 4, 16))
                if (sb.length >= length) break
                sb.append(Character.forDigit(v and 0x0F, 16))
                if (sb.length >= length) break
            }
            return sb.toString()
        }
    }

    private val cacheLock = Any()
    private var cacheIndexInitialized = false
    private var totalCacheBytes = 0L
    private val dirSizeMap = HashMap<String, Long>()

    /**
     * Anti-aliasing 5-tap FIR low-pass filter followed by 2:1 decimation (48 kHz -> 24 kHz)
     * encoded as signed 16-bit little-endian mono PCM bytes.
     */
    internal fun downsample48kTo24kPcm16(pcm48k: FloatArray): ByteArray {
        if (pcm48k.isEmpty()) return ByteArray(0)
        val outSamples = (pcm48k.size + 1) / 2
        val outBytes = ByteArray(outSamples * 2)
        val lastIdx = pcm48k.lastIndex
        var outByteIdx = 0
        for (i in 0 until outSamples) {
            val center = i * 2
            var acc = 0.0f
            for (tapIdx in FIR_TAPS.indices) {
                val sampleIdx = (center + tapIdx - 2).coerceIn(0, lastIdx)
                acc += pcm48k[sampleIdx] * FIR_TAPS[tapIdx]
            }
            val clamped = acc.coerceIn(-1.0f, 1.0f)
            val s = (clamped * 32767.0f).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            outBytes[outByteIdx++] = (s and 0xFF).toByte()
            outBytes[outByteIdx++] = ((s ushr 8) and 0xFF).toByte()
        }
        return outBytes
    }

    fun writeSentenceFrom48kFloat(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        sentenceIndex: Int,
        sanitizedText: String,
        pcm48k: FloatArray
    ): Boolean {
        if (pcm48k.isEmpty() || sentenceIndex < 0) return false
        val bytes = downsample48kTo24kPcm16(pcm48k)
        if (bytes.isEmpty()) return false

        synchronized(cacheLock) {
            val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return false
            if (!dir.exists() && !dir.mkdirs()) {
                Log.w(TAG, "Unable to create chapter cache directory: ${dir.absolutePath}")
                return false
            }
            val target = resolveSentenceFile(dir, sentenceIndex, sanitizedText) ?: return false
            val prevTargetLen = if (target.isFile) target.length() else 0L
            val tmpFile = File(dir, "${target.name}.tmp")
            val wroteOk = try {
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(bytes)
                }
                if (target.exists() && !target.delete()) {
                    Log.w(TAG, "Failed replacing existing cache file: ${target.name}")
                }
                if (!tmpFile.renameTo(target)) {
                    // Fallback copy if rename across filesystem quirk fails
                    tmpFile.copyTo(target, overwrite = true)
                    tmpFile.delete()
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Failed writing sentence cache ${target.name}: ${e.message}")
                runCatching { tmpFile.delete() }
                false
            }
            if (!wroteOk) return false

            ensureCacheIndexLocked()
            val newTargetLen = bytes.size.toLong()
            val sizeDelta = newTargetLen - prevTargetLen
            val prevDirSize = dirSizeMap[dir.name] ?: 0L
            dirSizeMap[dir.name] = (prevDirSize + sizeDelta).coerceAtLeast(0L)
            totalCacheBytes = (totalCacheBytes + sizeDelta).coerceAtLeast(0L)

            val now = System.currentTimeMillis()
            dir.setLastModified(now)
            evictOldChaptersIfNeededLocked(protectedDir = dir)
            return true
        }
    }

    fun readSentencePcm16(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        sentenceIndex: Int,
        sanitizedText: String
    ): ShortArray? {
        if (sentenceIndex < 0) return null
        val file = synchronized(cacheLock) {
            val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return null
            val target = resolveSentenceFile(dir, sentenceIndex, sanitizedText) ?: return null
            if (!target.isFile) return null
            val len = target.length()
            if (len < 2L || len > MAX_CACHE_FILE_BYTES) return null
            target
        }

        return try {
            val fileLen = file.length()
            if (fileLen < 2L || fileLen > MAX_CACHE_FILE_BYTES) return null
            val targetLen = fileLen.toInt()
            val buf = ByteArray(targetLen)
            var totalRead = 0
            FileInputStream(file).use { fis ->
                while (totalRead < targetLen) {
                    val read = fis.read(buf, totalRead, targetLen - totalRead)
                    if (read <= 0) break
                    totalRead += read
                }
            }
            val sampleCount = totalRead / 2
            if (sampleCount <= 0) return null
            val shorts = ShortArray(sampleCount)
            var bytePos = 0
            for (i in 0 until sampleCount) {
                val lo = buf[bytePos++].toInt() and 0xFF
                val hi = buf[bytePos++].toInt()
                shorts[i] = ((hi shl 8) or lo).toShort()
            }
            shorts
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading sentence cache ${file.name}: ${e.message}")
            null
        }
    }

    fun hasSentence(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        sentenceIndex: Int,
        sanitizedText: String
    ): Boolean {
        if (sentenceIndex < 0) return false
        val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return false
        val target = resolveSentenceFile(dir, sentenceIndex, sanitizedText) ?: return false
        return target.isFile && target.length() >= 2L
    }

    fun getSentenceDurationSeconds(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        sentenceIndex: Int,
        sanitizedText: String
    ): Float {
        if (sentenceIndex < 0) return 0f
        val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return 0f
        val target = resolveSentenceFile(dir, sentenceIndex, sanitizedText) ?: return 0f
        if (!target.isFile) return 0f
        val samples = target.length() / 2L
        return if (samples > 0L) samples.toFloat() / CACHE_SAMPLE_RATE.toFloat() else 0f
    }

    fun countCachedSentences(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        speakableEntries: List<Pair<Int, String>>
    ): Int {
        if (speakableEntries.isEmpty()) return 0
        val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return 0
        if (!dir.isDirectory) return 0
        val existingNames = dir.list()?.toHashSet() ?: return 0
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0
        for ((idx, sanitizedText) in speakableEntries) {
            if (idx < 0) continue
            val textHash = sha256Hex(digest, sanitizedText, 12)
            val expectedName = "s_${idx}_${textHash}.pcm16"
            if (expectedName in existingNames) {
                count++
            }
        }
        return count
    }

    /**
     * Snapshots all cached sentence durations (in seconds) for a chapter in a single directory scan,
     * avoiding O(N^2) per-sentence canonicalPath checks and repeated SHA-256 allocations.
     */
    fun snapshotChapterDurationsSec(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        sanitizedTexts: List<String>,
        speakableMask: BooleanArray
    ): FloatArray {
        val result = FloatArray(sanitizedTexts.size)
        if (sanitizedTexts.isEmpty() || bookId.isBlank() || voiceId.isBlank()) return result
        val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return result
        if (!dir.isDirectory) return result
        val files = dir.listFiles() ?: return result
        if (files.isEmpty()) return result

        val fileLengths = HashMap<String, Long>(files.size * 2)
        for (f in files) {
            if (f.isFile) {
                val len = f.length()
                if (len >= 2L) {
                    fileLengths[f.name] = len
                }
            }
        }
        if (fileLengths.isEmpty()) return result

        val digest = MessageDigest.getInstance("SHA-256")
        val count = min(sanitizedTexts.size, speakableMask.size)
        for (idx in 0 until count) {
            if (!speakableMask[idx]) continue
            val textHash = sha256Hex(digest, sanitizedTexts[idx], 12)
            val expectedName = "s_${idx}_${textHash}.pcm16"
            val len = fileLengths[expectedName] ?: continue
            val samples = len / 2L
            if (samples > 0L) {
                result[idx] = samples.toFloat() / CACHE_SAMPLE_RATE.toFloat()
            }
        }
        return result
    }

    fun touchChapter(bookId: String, chapterNumber: Int, voiceId: String) {
        synchronized(cacheLock) {
            val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return
            if (dir.isDirectory) {
                dir.setLastModified(System.currentTimeMillis())
            }
        }
    }

    fun deleteBookCache(bookId: String) {
        val prefix = "${sha256Hex(bookId, 12)}_ch"
        synchronized(cacheLock) {
            val children = cacheRootDir.listFiles() ?: return
            for (child in children) {
                if (child.isDirectory && child.name.startsWith(prefix)) {
                    val deleted = runCatching { child.deleteRecursively() }
                        .onFailure { e -> Log.w(TAG, "Failed deleting book cache dir ${child.name}: ${e.message}") }
                        .getOrDefault(false)
                    if (deleted && cacheIndexInitialized) {
                        val removedSize = dirSizeMap.remove(child.name) ?: 0L
                        totalCacheBytes = (totalCacheBytes - removedSize).coerceAtLeast(0L)
                    } else if (!deleted) {
                        cacheIndexInitialized = false
                    }
                }
            }
        }
    }

    fun clearAll() {
        synchronized(cacheLock) {
            val children = cacheRootDir.listFiles() ?: run {
                dirSizeMap.clear()
                totalCacheBytes = 0L
                cacheIndexInitialized = true
                return
            }
            var allDeleted = true
            for (child in children) {
                val ok = runCatching { child.deleteRecursively() }
                    .onFailure { e -> Log.w(TAG, "Failed clearing cache entry ${child.name}: ${e.message}") }
                    .getOrDefault(false)
                if (!ok) allDeleted = false
            }
            if (allDeleted) {
                dirSizeMap.clear()
                totalCacheBytes = 0L
                cacheIndexInitialized = true
            } else {
                cacheIndexInitialized = false
            }
        }
    }

    fun getTotalCacheSizeBytes(): Long {
        synchronized(cacheLock) {
            if (!cacheRootDir.isDirectory) return 0L
            ensureCacheIndexLocked()
            return totalCacheBytes
        }
    }

    fun listCachedChapterNumbers(bookId: String, voiceId: String): Set<Int> {
        if (bookId.isBlank() || voiceId.isBlank()) return emptySet()
        val bookPrefix = "${sha256Hex(bookId, 12)}_ch"
        val voiceSuffix = "_${sha256Hex(voiceId, 10)}_${CACHE_FORMAT_VERSION}"
        synchronized(cacheLock) {
            val children = cacheRootDir.listFiles() ?: return emptySet()
            val result = HashSet<Int>()
            for (child in children) {
                if (!child.isDirectory) continue
                val name = child.name
                if (!name.startsWith(bookPrefix) || !name.endsWith(voiceSuffix)) continue
                val chapNum = name.removePrefix(bookPrefix).removeSuffix(voiceSuffix).toIntOrNull() ?: continue
                val hasAudio = child.listFiles()?.any { f ->
                    f.isFile && f.name.endsWith(".pcm16") && f.length() >= 2L
                } == true
                if (hasAudio) {
                    result.add(chapNum)
                }
            }
            return result
        }
    }

    /**
     * Streams all cached 24 kHz mono PCM16 sentences of a chapter sequentially into a standard
     * RIFF/WAVE (.wav) [outputStream] with bounded 8 KB I/O buffers (Zero-OOM).
     */
    fun exportChapterToWavStream(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        speakableEntries: List<Pair<Int, String>>,
        sentencePauseMs: Long,
        outputStream: OutputStream
    ): Boolean {
        if (speakableEntries.isEmpty() || bookId.isBlank() || voiceId.isBlank()) return false

        val orderedFiles = synchronized(cacheLock) {
            val dir = resolveChapterDir(bookId, chapterNumber, voiceId) ?: return false
            if (!dir.isDirectory) return false
            val files = ArrayList<Pair<File, Long>>(speakableEntries.size)
            for ((idx, sanitizedText) in speakableEntries) {
                if (idx < 0) continue
                val f = resolveSentenceFile(dir, idx, sanitizedText) ?: continue
                if (f.isFile && f.length() >= 2L) {
                    val alignedLen = f.length() - (f.length() % 2L)
                    if (alignedLen >= 2L) {
                        files.add(f to alignedLen)
                    }
                }
            }
            files
        }
        if (orderedFiles.isEmpty()) return false

        val pauseSamples = ((sentencePauseMs.coerceIn(0L, 2500L) / 1000.0) * CACHE_SAMPLE_RATE)
            .roundToInt()
            .coerceAtLeast(0)
        val pauseBytes = pauseSamples * 2
        val gapCount = (orderedFiles.size - 1).coerceAtLeast(0)
        val totalPcmBytes = orderedFiles.sumOf { it.second } + gapCount.toLong() * pauseBytes.toLong()
        if (totalPcmBytes <= 0L || totalPcmBytes > 0xFFFF_FF00L) return false

        return try {
            writeWavHeader(outputStream, totalPcmBytes, CACHE_SAMPLE_RATE)
            val ioBuf = ByteArray(8192)
            val silenceBuf = if (pauseBytes > 0) ByteArray(min(8192, pauseBytes)) else ByteArray(0)

            for (i in orderedFiles.indices) {
                val (file, alignedLen) = orderedFiles[i]
                var remaining = alignedLen
                FileInputStream(file).use { fis ->
                    while (remaining > 0L) {
                        val toRead = min(ioBuf.size.toLong(), remaining).toInt()
                        val read = fis.read(ioBuf, 0, toRead)
                        if (read <= 0) break
                        outputStream.write(ioBuf, 0, read)
                        remaining -= read
                    }
                }
                if (i < orderedFiles.lastIndex && pauseBytes > 0) {
                    var silenceRemaining = pauseBytes
                    while (silenceRemaining > 0) {
                        val toWrite = min(silenceBuf.size, silenceRemaining)
                        outputStream.write(silenceBuf, 0, toWrite)
                        silenceRemaining -= toWrite
                    }
                }
            }
            outputStream.flush()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed exporting chapter $chapterNumber to WAV: ${e.message}")
            false
        }
    }

    private fun writeWavHeader(out: OutputStream, dataSizeBytes: Long, sampleRate: Int) {
        val riffSize = (36L + dataSizeBytes).toInt()
        val dataSize = dataSizeBytes.toInt()
        val byteRate = sampleRate * 2 // 1 channel * 16 bits / 8
        val header = ByteArray(44)
        // RIFF chunk
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeInt32Le(header, 4, riffSize)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        // fmt subchunk
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeInt32Le(header, 16, 16) // PCM fmt chunk size
        writeInt16Le(header, 20, 1)  // PCM format
        writeInt16Le(header, 22, 1)  // Mono
        writeInt32Le(header, 24, sampleRate)
        writeInt32Le(header, 28, byteRate)
        writeInt16Le(header, 32, 2)  // BlockAlign
        writeInt16Le(header, 34, 16) // BitsPerSample
        // data subchunk
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeInt32Le(header, 40, dataSize)
        out.write(header)
    }

    private fun writeInt32Le(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeInt16Le(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun pruneChaptersForPolicy(
        bookId: String,
        currentChapterNumber: Int,
        voiceId: String,
        policy: VieNeuCacheRetentionPolicy
    ) {
        if (policy == VieNeuCacheRetentionPolicy.KEEP_LRU_250MB || bookId.isBlank() || voiceId.isBlank()) {
            return
        }
        val minKeepChapter = when (policy) {
            VieNeuCacheRetentionPolicy.DELETE_AFTER_CHAPTER -> currentChapterNumber
            VieNeuCacheRetentionPolicy.KEEP_PREVIOUS_ONE -> (currentChapterNumber - 1).coerceAtLeast(1)
            VieNeuCacheRetentionPolicy.KEEP_LRU_250MB -> return
        }
        val bookPrefix = "${sha256Hex(bookId, 12)}_ch"
        val voiceSuffix = "_${sha256Hex(voiceId, 10)}_${CACHE_FORMAT_VERSION}"
        synchronized(cacheLock) {
            val children = cacheRootDir.listFiles() ?: return
            for (child in children) {
                if (!child.isDirectory) continue
                val name = child.name
                if (!name.startsWith(bookPrefix) || !name.endsWith(voiceSuffix)) continue
                val chapNum = name.removePrefix(bookPrefix).removeSuffix(voiceSuffix).toIntOrNull() ?: continue
                if (chapNum < minKeepChapter) {
                    if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                        if (cacheIndexInitialized) {
                            val removedSize = dirSizeMap.remove(name) ?: 0L
                            totalCacheBytes = (totalCacheBytes - removedSize).coerceAtLeast(0L)
                        }
                        Log.d(TAG, "Pruned VieNeu chapter $chapNum cache for policy=${policy.id}")
                    } else {
                        cacheIndexInitialized = false
                    }
                }
            }
        }
    }

    private fun ensureCacheIndexLocked() {
        if (cacheIndexInitialized) return
        dirSizeMap.clear()
        var total = 0L
        val children = cacheRootDir.listFiles()
        if (children != null) {
            for (child in children) {
                if (child.isDirectory) {
                    val size = directorySizeBytes(child)
                    dirSizeMap[child.name] = size
                    total += size
                } else if (child.isFile) {
                    total += child.length()
                }
            }
        }
        totalCacheBytes = total
        cacheIndexInitialized = true
    }

    private fun evictOldChaptersIfNeededLocked(protectedDir: File?) {
        if (maxCacheBytes <= 0L) return
        ensureCacheIndexLocked()
        if (totalCacheBytes <= maxCacheBytes) return

        val protectedCanonical = runCatching { protectedDir?.canonicalPath }.getOrNull()
        val sizedDirs = ArrayList<Pair<File, Long>>(dirSizeMap.size)
        for ((dirName, size) in dirSizeMap) {
            val dir = File(cacheRootDir, dirName)
            if (dir.isDirectory) {
                sizedDirs.add(dir to size)
            }
        }
        sizedDirs.sortBy { it.first.lastModified() }
        for ((dir, size) in sizedDirs) {
            if (totalCacheBytes <= maxCacheBytes) break
            val dirCanonical = runCatching { dir.canonicalPath }.getOrNull()
            if (protectedCanonical != null && dirCanonical == protectedCanonical) continue
            if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) {
                dirSizeMap.remove(dir.name)
                totalCacheBytes = (totalCacheBytes - size).coerceAtLeast(0L)
                Log.d(TAG, "Evicted old VieNeu cache chapter dir ${dir.name} (${size / 1024} KB)")
            }
        }
    }

    private fun directorySizeBytes(dir: File): Long {
        var sum = 0L
        val files = dir.listFiles() ?: return 0L
        for (f in files) {
            sum += if (f.isDirectory) directorySizeBytes(f) else f.length()
        }
        return sum
    }

    private fun chapterDirName(bookId: String, chapterNumber: Int, voiceId: String): String {
        val bookHash = sha256Hex(bookId, 12)
        val voiceHash = sha256Hex(voiceId, 10)
        val safeChap = chapterNumber.coerceAtLeast(0)
        return "${bookHash}_ch${safeChap}_${voiceHash}_${CACHE_FORMAT_VERSION}"
    }

    private fun sentenceFileName(sentenceIndex: Int, sanitizedText: String): String {
        val textHash = sha256Hex(sanitizedText, 12)
        return "s_${sentenceIndex}_${textHash}.pcm16"
    }

    private fun resolveChapterDir(bookId: String, chapterNumber: Int, voiceId: String): File? {
        if (!cacheRootDir.exists()) {
            cacheRootDir.mkdirs()
        }
        val candidate = File(cacheRootDir, chapterDirName(bookId, chapterNumber, voiceId))
        return if (isInsideRoot(candidate)) candidate else null
    }

    private fun resolveSentenceFile(chapterDir: File, sentenceIndex: Int, sanitizedText: String): File? {
        val candidate = File(chapterDir, sentenceFileName(sentenceIndex, sanitizedText))
        return if (isInsideRoot(candidate)) candidate else null
    }

    private fun isInsideRoot(target: File): Boolean {
        return try {
            val rootCanonical = cacheRootDir.canonicalPath
            val targetCanonical = target.canonicalPath
            targetCanonical == rootCanonical || targetCanonical.startsWith(rootCanonical + File.separator)
        } catch (e: Exception) {
            Log.w(TAG, "Canonical path validation failed: ${e.message}")
            false
        }
    }
}
