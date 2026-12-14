package com.vietreader.tts.data.tts

import android.content.Context
import android.util.Log
import com.vietreader.tts.domain.model.AiVoiceEngineType
import com.vietreader.tts.domain.model.VoiceCatalog
import com.vietreader.tts.domain.model.VoiceItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/**
 * Manages storage, extraction of shared `espeak-ng-data` + `tokens.txt`, real HTTP downloading
 * (with Pause/Resume & redirect handling from Hugging Face CDN), and file integrity validation
 * for Sherpa-ONNX Vietnamese VITS models.
 */
class AiVoiceModelManager(private val context: Context) {

    companion object {
        private const val TAG = "AiVoiceModelManager"
        private const val AI_VOICES_DIR_NAME = "ai_voices"
        private const val ESPEAK_DIR_NAME = "espeak-ng-data"
        private const val ESPEAK_MARKER_FILE = ".extracted_v2"
        private const val TOKENS_FILE_NAME = "tokens.txt"
        private const val MODEL_FILE_NAME = "model.onnx"
        private const val MODEL_PART_FILE_NAME = "model.onnx.part"
        private const val SHERPA_META_MARKER_FILE = ".sherpa_meta_v1"
        private const val DEFAULT_EXPECTED_BYTES = 63_516_173L
        private const val KITTEN_MIN_ONNX_BYTES = 5_000_000L
        private const val MAX_ARCHIVE_EXTRACT_BYTES = 500_000_000L
        private const val MAX_ESPEAK_EXTRACT_BYTES = 64L * 1024L * 1024L
        private const val MAX_MODEL_DOWNLOAD_BYTES = 500L * 1024L * 1024L
        private const val LEGACY_SUPERTONIC_PACKAGE_ID = "supertonic_3_int8"
        private val patchLock = Any()

        internal fun buildSherpaMetadataBytes(entries: List<Pair<String, String>>): ByteArray {
            val out = ByteArrayOutputStream()
            for ((key, value) in entries) {
                val entryOut = ByteArrayOutputStream()
                writeProtobufStringField(entryOut, 1, key)
                writeProtobufStringField(entryOut, 2, value)
                val entryBytes = entryOut.toByteArray()
                // Field 14 (metadata_props), wire type 2 (length-delimited) => 0x72
                writeProtobufVarint(out, (14 shl 3) or 2)
                writeProtobufVarint(out, entryBytes.size)
                out.write(entryBytes)
            }
            return out.toByteArray()
        }

        private fun writeProtobufStringField(out: ByteArrayOutputStream, fieldNumber: Int, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeProtobufVarint(out, (fieldNumber shl 3) or 2)
            writeProtobufVarint(out, bytes.size)
            out.write(bytes)
        }

        private fun writeProtobufVarint(out: ByteArrayOutputStream, value: Int) {
            var v = value
            while ((v and 0x7F.inv()) != 0) {
                out.write((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            out.write(v and 0x7F)
        }
    }

    data class KittenModelFiles(
        val model: File,
        val voices: File,
        val tokens: File,
        val dataDir: File
    )

    private enum class VieNeuMagic {
        ONNX, ZIP, JSON, SEAP, RAW_DATA
    }

    private data class VieNeuFileSpec(
        val filename: String,
        val url: String,
        val expectedBytes: Long,
        val minBytes: Long,
        val magic: VieNeuMagic
    )

    private val vieNeuManifest = listOf(
        VieNeuFileSpec(
            filename = "config.json",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/config.json",
            expectedBytes = 2_152L,
            minBytes = 500L,
            magic = VieNeuMagic.JSON
        ),
        VieNeuFileSpec(
            filename = "tokenizer.json",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/tokenizer.json",
            expectedBytes = 22_320L,
            minBytes = 5_000L,
            magic = VieNeuMagic.JSON
        ),
        VieNeuFileSpec(
            filename = "codec_browser_onnx_meta.json",
            url = "${VoiceCatalog.VIENEU_CODEC_HF_BASE}/codec_browser_onnx_meta.json",
            expectedBytes = 17_036L,
            minBytes = 5_000L,
            magic = VieNeuMagic.JSON
        ),
        VieNeuFileSpec(
            filename = "vieneu_prefill.onnx",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/vieneu_prefill.onnx",
            expectedBytes = 1_090_823L,
            minBytes = 800_000L,
            magic = VieNeuMagic.ONNX
        ),
        VieNeuFileSpec(
            filename = "vieneu_decode_step.onnx",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/vieneu_decode_step.onnx",
            expectedBytes = 1_062_040L,
            minBytes = 800_000L,
            magic = VieNeuMagic.ONNX
        ),
        VieNeuFileSpec(
            filename = "vieneu_acoustic_cached.onnx",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/vieneu_acoustic_cached.onnx",
            expectedBytes = 7_207_223L,
            minBytes = 5_000_000L,
            magic = VieNeuMagic.ONNX
        ),
        VieNeuFileSpec(
            filename = "moss_audio_tokenizer_decode_step.onnx",
            url = "${VoiceCatalog.VIENEU_CODEC_HF_BASE}/moss_audio_tokenizer_decode_step.onnx",
            expectedBytes = 351_400L,
            minBytes = 250_000L,
            magic = VieNeuMagic.ONNX
        ),
        VieNeuFileSpec(
            filename = "vieneu_v3_heads.npz",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/vieneu_v3_heads.npz",
            expectedBytes = 52_219_622L,
            minBytes = 45_000_000L,
            magic = VieNeuMagic.ZIP
        ),
        VieNeuFileSpec(
            filename = "moss_audio_tokenizer_decode_shared.data",
            url = "${VoiceCatalog.VIENEU_CODEC_HF_BASE}/moss_audio_tokenizer_decode_shared.data",
            expectedBytes = 44_198_912L,
            minBytes = 40_000_000L,
            magic = VieNeuMagic.RAW_DATA
        ),
        VieNeuFileSpec(
            filename = "sea_g2p.bin",
            url = VoiceCatalog.VIENEU_SEA_G2P_URL,
            expectedBytes = 62_829_820L,
            minBytes = 55_000_000L,
            magic = VieNeuMagic.SEAP
        ),
        VieNeuFileSpec(
            filename = "vieneu_backbone_shared.data",
            url = "${VoiceCatalog.VIENEU_V3_HF_BASE}/vieneu_backbone_shared.data",
            expectedBytes = 103_891_968L,
            minBytes = 90_000_000L,
            magic = VieNeuMagic.RAW_DATA
        )
    )

    private val extractMutex = Mutex()

    val appContext: Context
        get() = context.applicationContext

    val baseDir: File
        get() = File(context.filesDir, AI_VOICES_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

    val espeakDataDir: File
        get() = File(baseDir, ESPEAK_DIR_NAME)

    val sharedTokensFile: File
        get() = File(baseDir, TOKENS_FILE_NAME)

    private fun resolveStorageKey(voiceId: String): String {
        return VoiceCatalog.defaultAiVoiceItems
            .find { it.id == voiceId }
            ?.storageKey
            ?: voiceId
    }

    fun getVoiceDir(voiceId: String): File {
        return File(baseDir, resolveStorageKey(voiceId)).apply {
            if (!exists()) mkdirs()
        }
    }

    fun getModelFile(voiceId: String): File {
        return File(getVoiceDir(voiceId), MODEL_FILE_NAME)
    }

    fun getPartFile(voiceId: String): File {
        return File(getVoiceDir(voiceId), MODEL_PART_FILE_NAME)
    }

    /**
     * Removes any leftover Supertonic 3 files from earlier test builds so device storage is reclaimed.
     */
    fun cleanupLegacySupertonicPackage() {
        runCatching {
            val dir = File(baseDir, LEGACY_SUPERTONIC_PACKAGE_ID)
            val partFile = File(baseDir, "$LEGACY_SUPERTONIC_PACKAGE_ID.tar.bz2.part")
            val tmpDir = File(baseDir, "$LEGACY_SUPERTONIC_PACKAGE_ID.tmp")
            if (partFile.exists()) partFile.delete()
            if (tmpDir.exists()) tmpDir.deleteRecursively()
            if (dir.exists()) {
                dir.deleteRecursively()
                Log.i(TAG, "Cleaned up legacy Supertonic 3 package directory")
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed cleaning legacy Supertonic package: ${e.message}")
        }
    }

    fun getKittenFiles(packageId: String): KittenModelFiles? {
        return getKittenFilesInDir(File(baseDir, packageId))
    }

    private fun getKittenFilesInDir(dir: File): KittenModelFiles? {
        if (!dir.exists() || !dir.isDirectory) return null
        val onnxFile = dir.listFiles()
            ?.firstOrNull { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
            ?: return null
        val voicesFile = File(dir, "voices.bin")
        val tokensFile = File(dir, TOKENS_FILE_NAME)
        val bundledEspeak = File(dir, ESPEAK_DIR_NAME)
        val resolvedEspeak = if (File(bundledEspeak, "phontab").exists()) bundledEspeak else espeakDataDir
        return KittenModelFiles(
            model = onnxFile,
            voices = voicesFile,
            tokens = tokensFile,
            dataDir = resolvedEspeak
        )
    }

    fun isKittenPackageInstalled(packageId: String): Boolean {
        return validateKittenFilesInDir(File(baseDir, packageId))
    }

    fun getVieNeuDir(packageId: String = VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID): File {
        return File(baseDir, packageId)
    }

    fun isVieNeuPackageInstalled(packageId: String = VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID): Boolean {
        val dir = getVieNeuDir(packageId)
        if (!dir.exists() || !dir.isDirectory) return false
        return vieNeuManifest.all { spec ->
            isValidVieNeuFile(File(dir, spec.filename), spec)
        }
    }

    private fun isValidVieNeuFile(file: File, spec: VieNeuFileSpec): Boolean {
        if (!file.exists() || !file.isFile || file.length() < spec.minBytes) return false
        return when (spec.magic) {
            VieNeuMagic.ONNX -> isValidOnnxModelFile(file, spec.minBytes)
            VieNeuMagic.ZIP -> hasMagicBytes(file, byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            VieNeuMagic.SEAP -> hasMagicBytes(file, byteArrayOf('S'.code.toByte(), 'E'.code.toByte(), 'A'.code.toByte(), 'P'.code.toByte()))
            VieNeuMagic.JSON -> runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    var b = raf.read()
                    while (b == ' '.code || b == '\n'.code || b == '\r'.code || b == '\t'.code) {
                        b = raf.read()
                    }
                    b == '{'.code
                }
            }.getOrDefault(false)
            VieNeuMagic.RAW_DATA -> file.length() >= (spec.expectedBytes * 0.99).toLong()
        }
    }

    private fun hasMagicBytes(file: File, magic: ByteArray): Boolean {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < magic.size) return@use false
                val buf = ByteArray(magic.size)
                raf.readFully(buf)
                buf.contentEquals(magic)
            }
        }.getOrDefault(false)
    }

    private fun validateKittenFilesInDir(dir: File): Boolean {
        val files = getKittenFilesInDir(dir) ?: return false
        return isValidOnnxModelFile(files.model, KITTEN_MIN_ONNX_BYTES) &&
            files.voices.exists() && files.voices.isFile && files.voices.length() > 0L &&
            files.tokens.exists() && files.tokens.isFile && files.tokens.length() > 0L
    }

    /**
     * Checks whether the model for [voiceId] is completely downloaded and passes
     * size + ONNX Protobuf header integrity checks.
     * Automatically cleans up any corrupted `model.onnx` file so JNI never attempts to load it.
     */
    fun isModelInstalled(voiceId: String, minBytes: Long = 50_000_000L): Boolean {
        val voiceItem = VoiceCatalog.defaultAiVoiceItems.find { it.id == voiceId }
        if (voiceItem?.engineType == AiVoiceEngineType.VIENEU_V3_TURBO) {
            return isVieNeuPackageInstalled(voiceItem.storageKey)
        }
        if (voiceItem?.engineType == AiVoiceEngineType.KITTEN_EN) {
            return isKittenPackageInstalled(voiceItem.storageKey)
        }
        val modelFile = getModelFile(voiceId)
        if (!modelFile.exists() || !modelFile.isFile) return false
        if (!isValidOnnxModelFile(modelFile, minBytes)) {
            Log.w(TAG, "Deleting corrupted or incomplete ONNX model file: ${modelFile.absolutePath}")
            runCatching { modelFile.delete() }
            return false
        }
        if (voiceItem?.sharedPackageId == VoiceCatalog.CAKE_PIPER_V3_PACKAGE_ID) {
            ensureCakeMetadataPatched(modelFile, voiceItem.storageKey)
        }
        return true
    }

    private fun ensureCakeMetadataPatched(modelFile: File, storageKey: String) {
        synchronized(patchLock) {
            val marker = File(File(baseDir, storageKey), SHERPA_META_MARKER_FILE)
            if (marker.exists()) return
            runCatching {
                appendSherpaPiperMetadata(
                    modelFile = modelFile,
                    numSpeakers = 5,
                    sampleRate = 22050,
                    voice = "vi"
                )
                marker.writeText("ok")
                Log.i(TAG, "Patched Sherpa-ONNX metadata props on ${modelFile.absolutePath}")
            }.onFailure { err ->
                Log.w(TAG, "Failed patching Piper metadata on ${modelFile.absolutePath}: ${err.message}")
            }
        }
    }

    private fun appendSherpaPiperMetadata(
        modelFile: File,
        numSpeakers: Int,
        sampleRate: Int,
        voice: String
    ) {
        val metadataBytes = buildSherpaMetadataBytes(
            listOf(
                "model_type" to "vits",
                "comment" to "piper",
                "language" to "Vietnamese",
                "voice" to voice,
                "version" to "1",
                "has_espeak" to "1",
                "has_g2pw" to "0",
                "n_speakers" to numSpeakers.toString(),
                "sample_rate" to sampleRate.toString()
            )
        )
        FileOutputStream(modelFile, true).use { fos ->
            fos.write(metadataBytes)
            fos.flush()
        }
    }

    /**
     * Verifies that [file] meets [minBytes] and starts with a valid ONNX `ModelProto` protobuf tag
     * (`0x08` = field 1 `ir_version`, varint) rather than an HTML error page or zeroed block.
     */
    private fun isValidOnnxModelFile(file: File, minBytes: Long): Boolean {
        if (!file.exists() || !file.isFile || file.length() < minBytes) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val firstByte = raf.read()
                val secondByte = raf.read()
                // Standard ONNX ModelProto begins with 0x08 (field 1: ir_version, wire type 0)
                // followed by a small positive IR version (1..20), never '<' (0x3C HTML) or 0x00
                firstByte == 0x08 && secondByte in 1..32
            }
        }.getOrDefault(false)
    }

    fun getInstalledAiVoiceIds(): Set<String> {
        return VoiceCatalog.defaultAiVoiceItems
            .filter { isModelInstalled(it.id, it.expectedMinBytes) }
            .map { it.id }
            .toSet()
    }

    fun getTotalDownloadedSizeMb(): Int {
        var totalBytes = 0L
        for (item in VoiceCatalog.defaultAiVoiceItems.distinctBy { it.storageKey }) {
            if (item.engineType == AiVoiceEngineType.KITTEN_EN ||
                item.engineType == AiVoiceEngineType.VIENEU_V3_TURBO
            ) {
                val pkgDir = File(baseDir, item.storageKey)
                if (pkgDir.exists() && pkgDir.isDirectory) {
                    totalBytes += pkgDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                }
            } else {
                val file = getModelFile(item.id)
                if (file.exists()) {
                    totalBytes += file.length()
                }
            }
        }
        return (totalBytes / (1024.0 * 1024.0)).roundToInt()
    }

    /**
     * Ensures `espeak-ng-data` and `tokens.txt` are extracted from `assets/` into `filesDir/ai_voices/`.
     */
    suspend fun ensureSharedAssetsReady(): Result<Pair<File, File>> = withContext(Dispatchers.IO) {
        extractMutex.withLock {
            runCatching {
                // 1. Extract tokens.txt
                if (!sharedTokensFile.exists() || sharedTokensFile.length() < 100L) {
                    runCatching {
                        context.assets.open(TOKENS_FILE_NAME).use { input ->
                            FileOutputStream(sharedTokensFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                    }.onFailure {
                        downloadSmallFile(VoiceCatalog.SHARED_TOKENS_URL, sharedTokensFile)
                    }
                }

                // 2. Extract espeak-ng-data.zip
                val marker = File(espeakDataDir, ESPEAK_MARKER_FILE)
                val phontab = File(espeakDataDir, "phontab")
                if (!marker.exists() || !phontab.exists()) {
                    Log.i(TAG, "Extracting espeak-ng-data.zip from assets...")
                    if (espeakDataDir.exists()) {
                        espeakDataDir.deleteRecursively()
                    }
                    espeakDataDir.mkdirs()
                    val canonicalBaseRoot = baseDir.canonicalPath + File.separator
                    val canonicalEspeakRoot = espeakDataDir.canonicalPath + File.separator
                    var totalEspeakBytes = 0L

                    context.assets.open("espeak-ng-data.zip").use { rawIn ->
                        ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
                            var entry = zis.nextEntry
                            val buffer = ByteArray(32 * 1024)
                            while (entry != null) {
                                val rawName = entry.name.replace('\\', '/').trimStart('/')
                                val isDirEntry = entry.isDirectory || rawName.endsWith("/")
                                val cleanRelPath = rawName.trimEnd('/')
                                if (cleanRelPath.isNotEmpty()) {
                                    val relativePath = if (
                                        cleanRelPath == ESPEAK_DIR_NAME ||
                                        cleanRelPath.startsWith("$ESPEAK_DIR_NAME/")
                                    ) {
                                        cleanRelPath
                                    } else {
                                        "$ESPEAK_DIR_NAME/$cleanRelPath"
                                    }
                                    val outFile = File(baseDir, relativePath)
                                    val canonicalOut = outFile.canonicalPath
                                    if (!canonicalOut.startsWith(canonicalEspeakRoot) &&
                                        canonicalOut != espeakDataDir.canonicalPath &&
                                        !canonicalOut.startsWith(canonicalBaseRoot + ESPEAK_DIR_NAME + File.separator)
                                    ) {
                                        throw SecurityException("Zip Slip detected in espeak-ng-data.zip: ${entry.name}")
                                    }
                                    if (isDirEntry) {
                                        if (outFile.exists() && !outFile.isDirectory) {
                                            outFile.delete()
                                        }
                                        outFile.mkdirs()
                                    } else {
                                        val parent = outFile.parentFile
                                        if (parent != null) {
                                            if (parent.exists() && !parent.isDirectory) {
                                                parent.delete()
                                            }
                                            parent.mkdirs()
                                        }
                                        if (outFile.exists() && outFile.isDirectory) {
                                            outFile.deleteRecursively()
                                        }
                                        FileOutputStream(outFile).use { fos ->
                                            var count: Int
                                            while (zis.read(buffer).also { count = it } != -1) {
                                                totalEspeakBytes += count
                                                if (totalEspeakBytes > MAX_ESPEAK_EXTRACT_BYTES) {
                                                    error("Kích thước giải nén espeak-ng-data vượt quá giới hạn an toàn")
                                                }
                                                fos.write(buffer, 0, count)
                                            }
                                        }
                                    }
                                }
                                zis.closeEntry()
                                entry = zis.nextEntry
                            }
                        }
                    }
                    marker.writeText("ok")
                    Log.i(TAG, "espeak-ng-data extracted successfully to ${espeakDataDir.absolutePath}")
                }

                espeakDataDir to sharedTokensFile
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }
        }
    }

    /**
     * Downloads the model (single `.onnx` or shared `.tar.bz2` package) for [voice]
     * with Pause/Resume support, real-time progress reporting, and file integrity verification.
     */
    suspend fun downloadVoiceModel(
        voice: VoiceItem,
        isPausedProvider: () -> Boolean,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val downloadUrl = voice.modelDownloadUrl
                ?: error("Không tìm thấy đường dẫn tải cho giọng ${voice.name}")

            if (voice.engineType == AiVoiceEngineType.VIENEU_V3_TURBO) {
                return@runCatching downloadVieNeuPackage(
                    voice = voice,
                    isPausedProvider = isPausedProvider,
                    onProgress = onProgress
                )
            }

            if (voice.engineType == AiVoiceEngineType.KITTEN_EN) {
                return@runCatching downloadAndExtractKittenPackage(
                    voice = voice,
                    downloadUrl = downloadUrl,
                    isPausedProvider = isPausedProvider,
                    onProgress = onProgress
                )
            }

            // Ensure shared espeak-ng-data and tokens.txt are ready first
            ensureSharedAssetsReady().getOrThrow()

            val targetFile = getModelFile(voice.id)
            if (isModelInstalled(voice.id, voice.expectedMinBytes)) {
                onProgress(100)
                return@runCatching targetFile
            }

            val fallbackBytes = if (voice.sharedPackageId == VoiceCatalog.CAKE_PIPER_V3_PACKAGE_ID) {
                VoiceCatalog.CAKE_PIPER_V3_EXPECTED_BYTES
            } else {
                DEFAULT_EXPECTED_BYTES
            }
            val partFile = getPartFile(voice.id)
            downloadFileWithResume(
                downloadUrl = downloadUrl,
                voiceName = voice.name,
                partFile = partFile,
                fallbackExpectedBytes = fallbackBytes,
                progressStart = 1,
                progressEnd = 99,
                isPausedProvider = isPausedProvider,
                onProgress = onProgress
            )

            // Integrity check (size + ONNX Protobuf magic header) before committing model.onnx
            if (!isValidOnnxModelFile(partFile, voice.expectedMinBytes)) {
                val actualLen = if (partFile.exists()) partFile.length() else 0L
                runCatching { partFile.delete() }
                error("File mô hình tải về bị hỏng hoặc chưa hoàn chỉnh ($actualLen bytes)")
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            val renamed = partFile.renameTo(targetFile)
            if (!renamed) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            if (voice.sharedPackageId == VoiceCatalog.CAKE_PIPER_V3_PACKAGE_ID) {
                ensureCakeMetadataPatched(targetFile, voice.storageKey)
            }

            onProgress(100)
            Log.i(TAG, "Successfully downloaded AI voice '${voice.name}' (${targetFile.length()} bytes)")
            targetFile
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }

    private suspend fun downloadAndExtractKittenPackage(
        voice: VoiceItem,
        downloadUrl: String,
        isPausedProvider: () -> Boolean,
        onProgress: (Int) -> Unit
    ): File {
        ensureSharedAssetsReady().getOrThrow()

        val packageKey = voice.storageKey
        val targetDir = File(baseDir, packageKey)
        if (isKittenPackageInstalled(packageKey)) {
            onProgress(100)
            return targetDir
        }

        val archivePartFile = File(baseDir, "$packageKey.tar.bz2.part")
        val stagingDir = File(baseDir, "$packageKey.tmp")

        downloadFileWithResume(
            downloadUrl = downloadUrl,
            voiceName = voice.name,
            partFile = archivePartFile,
            fallbackExpectedBytes = VoiceCatalog.KITTEN_EN_EXPECTED_ARCHIVE_BYTES,
            progressStart = 1,
            progressEnd = 85,
            isPausedProvider = isPausedProvider,
            onProgress = onProgress
        )

        if (archivePartFile.length() < voice.expectedMinBytes) {
            val actualLen = archivePartFile.length()
            runCatching { archivePartFile.delete() }
            error("Gói mô hình tải về chưa hoàn chỉnh ($actualLen bytes)")
        }

        extractTarBz2Archive(
            archiveFile = archivePartFile,
            stagingDir = stagingDir,
            onProgress = onProgress
        )

        if (!validateKittenFilesInDir(stagingDir)) {
            runCatching { stagingDir.deleteRecursively() }
            runCatching { archivePartFile.delete() }
            error("Gói mô hình KittenTTS thiếu file thành phần hoặc bị hỏng sau giải nén")
        }

        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        val renamed = stagingDir.renameTo(targetDir)
        if (!renamed) {
            stagingDir.copyRecursively(targetDir, overwrite = true)
            stagingDir.deleteRecursively()
        }
        runCatching { archivePartFile.delete() }

        onProgress(100)
        Log.i(TAG, "Successfully installed KittenTTS package '$packageKey' to ${targetDir.absolutePath}")
        return targetDir
    }

    private suspend fun downloadVieNeuPackage(
        voice: VoiceItem,
        isPausedProvider: () -> Boolean,
        onProgress: (Int) -> Unit
    ): File {
        val packageKey = voice.storageKey
        val targetDir = getVieNeuDir(packageKey).apply {
            if (!exists()) mkdirs()
        }
        if (isVieNeuPackageInstalled(packageKey)) {
            onProgress(100)
            return targetDir
        }

        val totalExpectedBytes = vieNeuManifest.sumOf { it.expectedBytes }.coerceAtLeast(1L)
        var completedBytes = 0L

        for (spec in vieNeuManifest) {
            coroutineContext.ensureActive()
            val targetFile = File(targetDir, spec.filename)
            if (isValidVieNeuFile(targetFile, spec)) {
                completedBytes += spec.expectedBytes
                val pct = (1 + ((completedBytes * 98) / totalExpectedBytes).toInt()).coerceIn(1, 99)
                onProgress(pct)
                continue
            }

            val startPct = (1 + ((completedBytes * 98) / totalExpectedBytes).toInt()).coerceIn(1, 98)
            val endPct = (1 + (((completedBytes + spec.expectedBytes) * 98) / totalExpectedBytes).toInt())
                .coerceIn(startPct + 1, 99)

            val partFile = File(targetDir, "${spec.filename}.part")
            downloadFileWithResume(
                downloadUrl = spec.url,
                voiceName = "${voice.name} (${spec.filename})",
                partFile = partFile,
                fallbackExpectedBytes = spec.expectedBytes,
                progressStart = startPct,
                progressEnd = endPct,
                isPausedProvider = isPausedProvider,
                onProgress = onProgress
            )

            if (!isValidVieNeuFile(partFile, spec)) {
                val actualLen = if (partFile.exists()) partFile.length() else 0L
                runCatching { partFile.delete() }
                error("File ${spec.filename} tải về bị hỏng hoặc chưa hoàn chỉnh ($actualLen bytes)")
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            val renamed = partFile.renameTo(targetFile)
            if (!renamed) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            completedBytes += spec.expectedBytes
        }

        if (!isVieNeuPackageInstalled(packageKey)) {
            error("Gói VieNeu-TTS v3 Turbo chưa đủ thành phần hợp lệ sau khi tải")
        }

        onProgress(100)
        Log.i(TAG, "Successfully installed VieNeu-TTS v3 Turbo package to ${targetDir.absolutePath}")
        return targetDir
    }

    private suspend fun downloadFileWithResume(
        downloadUrl: String,
        voiceName: String,
        partFile: File,
        fallbackExpectedBytes: Long,
        progressStart: Int,
        progressEnd: Int,
        isPausedProvider: () -> Boolean,
        onProgress: (Int) -> Unit
    ) {
        partFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        var retried416 = false
        while (true) {
            while (isPausedProvider()) {
                coroutineContext.ensureActive()
                delay(200L)
            }
            coroutineContext.ensureActive()

            var existingBytes = if (partFile.exists()) partFile.length() else 0L
            val connection = openConnectionFollowingRedirects(downloadUrl, existingBytes)
            var pausedMidStream = false
            try {
                val responseCode = connection.responseCode
                if (responseCode == 416 && existingBytes > 0L && !retried416) {
                    retried416 = true
                    Log.w(TAG, "HTTP 416 for $voiceName at offset $existingBytes -> resetting .part and retrying")
                    partFile.delete()
                    continue
                }
                val isResumeSupported = responseCode == HttpURLConnection.HTTP_PARTIAL
                if (!isResumeSupported) {
                    existingBytes = 0L
                    if (partFile.exists()) partFile.delete()
                }

                if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
                    error("Máy chủ trả về mã lỗi HTTP $responseCode khi tải giọng $voiceName")
                }

                val contentLength = connection.contentLengthLong
                val totalBytes = when {
                    contentLength > 0L -> existingBytes + contentLength
                    else -> fallbackExpectedBytes
                }.coerceAtLeast(1L)
                if (totalBytes > MAX_MODEL_DOWNLOAD_BYTES) {
                    error("Dung lượng mô hình vượt quá giới hạn an toàn (${MAX_MODEL_DOWNLOAD_BYTES / (1024 * 1024)} MB)")
                }

                val span = (progressEnd - progressStart).coerceAtLeast(1)
                var downloadedBytes = existingBytes
                var lastReportedProgress = (progressStart + ((downloadedBytes * span) / totalBytes).toInt())
                    .coerceIn(progressStart, progressEnd)
                onProgress(lastReportedProgress)

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (existingBytes > 0L) {
                        raf.seek(existingBytes)
                    } else {
                        raf.setLength(0L)
                    }

                    BufferedInputStream(connection.inputStream, 64 * 1024).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            if (isPausedProvider()) {
                                // Release socket + file handle cleanly so CDN does not reset an idle TCP connection.
                                pausedMidStream = true
                                break
                            }

                            val read = input.read(buffer)
                            if (read == -1) break

                            if (downloadedBytes + read > MAX_MODEL_DOWNLOAD_BYTES) {
                                error("Dung lượng tải vượt quá giới hạn an toàn")
                            }
                            raf.write(buffer, 0, read)
                            downloadedBytes += read

                            val currentProgress = (progressStart + ((downloadedBytes * span) / totalBytes).toInt())
                                .coerceIn(progressStart, progressEnd)
                            if (currentProgress != lastReportedProgress) {
                                lastReportedProgress = currentProgress
                                onProgress(currentProgress)
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }

            if (!pausedMidStream) {
                break
            }
        }
    }

    private suspend fun extractTarBz2Archive(
        archiveFile: File,
        stagingDir: File,
        onProgress: (Int) -> Unit
    ) {
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }
        stagingDir.mkdirs()
        val canonicalStagingRoot = stagingDir.canonicalPath + File.separator

        onProgress(86)
        var totalExtractedBytes = 0L
        var extractedFilesCount = 0
        val buffer = ByteArray(64 * 1024)

        BufferedInputStream(FileInputStream(archiveFile), 64 * 1024).use { fileIn ->
            BZip2CompressorInputStream(fileIn, true).use { bzIn ->
                TarArchiveInputStream(bzIn).use { tarIn ->
                    var entry = tarIn.nextEntry
                    while (entry != null) {
                        coroutineContext.ensureActive()

                        val rawName = entry.name.replace('\\', '/').trimStart('/')
                        if (rawName.isNotEmpty()) {
                            val segments = rawName.split('/').filter { it.isNotEmpty() }
                            if (segments.any { it == ".." || it == "." || it.contains(':') }) {
                                throw SecurityException("Unsafe tar entry path: ${entry.name}")
                            }
                            if (entry.isSymbolicLink || entry.isLink) {
                                Log.w(TAG, "Skipping tar link entry: ${entry.name}")
                                entry = tarIn.nextEntry
                                continue
                            }

                            // Strip top-level archive folder (e.g., sherpa-onnx-supertonic-3-tts-int8-.../)
                            val relPath = if (segments.size > 1) {
                                segments.drop(1).joinToString(File.separator)
                            } else {
                                segments.joinToString(File.separator)
                            }

                            if (relPath.isNotEmpty() && !entry.isDirectory) {
                                val outFile = File(stagingDir, relPath)
                                if (!outFile.canonicalPath.startsWith(canonicalStagingRoot)) {
                                    throw SecurityException("Tar path traversal detected: ${entry.name}")
                                }
                                if (entry.size > 0L && totalExtractedBytes + entry.size > MAX_ARCHIVE_EXTRACT_BYTES) {
                                    error("Kích thước giải nén vượt quá giới hạn an toàn")
                                }
                                outFile.parentFile?.let { parent ->
                                    if (!parent.exists()) parent.mkdirs()
                                }
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = tarIn.read(buffer)
                                        if (read == -1) break
                                        totalExtractedBytes += read
                                        if (totalExtractedBytes > MAX_ARCHIVE_EXTRACT_BYTES) {
                                            error("Kích thước giải nén vượt quá giới hạn an toàn")
                                        }
                                        fos.write(buffer, 0, read)
                                    }
                                }
                                extractedFilesCount++
                                val extractProgress = (86 + (extractedFilesCount * 2)).coerceAtMost(99)
                                onProgress(extractProgress)
                            }
                        }
                        entry = tarIn.nextEntry
                    }
                }
            }
        }
    }

    fun deleteVoiceModel(voiceId: String): Boolean {
        return runCatching {
            val storageKey = VoiceCatalog.defaultAiVoiceItems
                .find { it.id == voiceId }
                ?.storageKey
                ?: voiceId
            val dir = File(baseDir, storageKey)
            val partFile = File(baseDir, "$storageKey.tar.bz2.part")
            val tmpDir = File(baseDir, "$storageKey.tmp")
            if (partFile.exists()) partFile.delete()
            if (tmpDir.exists()) tmpDir.deleteRecursively()
            if (dir.exists()) {
                dir.deleteRecursively()
            } else {
                true
            }
        }.onFailure { e ->
            Log.w(TAG, "Error deleting voice model '$voiceId': ${e.message}")
        }.getOrDefault(false)
    }

    private fun openConnectionFollowingRedirects(
        urlStr: String,
        rangeStartBytes: Long
    ): HttpURLConnection {
        var currentUrl = urlStr
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Wordwave-Android-TTS/1.2")
                if (rangeStartBytes > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStartBytes-")
                }
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) break
                val prevUrl = URL(currentUrl)
                val nextUrl = URL(prevUrl, location)
                if (prevUrl.protocol.equals("https", ignoreCase = true) &&
                    nextUrl.protocol.equals("http", ignoreCase = true)
                ) {
                    throw SecurityException("Blocked insecure HTTPS-to-HTTP redirect to $nextUrl")
                }
                currentUrl = nextUrl.toString()
                redirects++
            } else {
                return conn
            }
        }
        error("Quá nhiều lần chuyển hướng (redirect) khi kết nối tới $urlStr")
    }

    private fun downloadSmallFile(urlStr: String, targetFile: File) {
        val conn = openConnectionFollowingRedirects(urlStr, 0L)
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        var succeeded = false
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("Lỗi tải tệp cấu hình (HTTP $code)")
            }
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_ESPEAK_EXTRACT_BYTES) {
                            error("Tệp cấu hình vượt quá giới hạn kích thước")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            succeeded = true
        } finally {
            conn.disconnect()
            if (!succeeded && tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }
}
