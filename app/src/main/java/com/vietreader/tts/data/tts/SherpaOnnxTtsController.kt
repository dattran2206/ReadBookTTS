package com.vietreader.tts.data.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.vietreader.tts.data.parser.EnglishPhoneticNormalizer
import com.vietreader.tts.data.parser.EnglishSegmentDetector
import com.vietreader.tts.data.tts.vieneu.VieNeuAudiobookPlayer
import com.vietreader.tts.data.tts.vieneu.VieNeuChapterAudioCache
import com.vietreader.tts.data.tts.vieneu.VieNeuPresetVoiceBank
import com.vietreader.tts.data.tts.vieneu.VieNeuV3TurboEngine
import com.vietreader.tts.domain.model.AiVoiceEngineType
import com.vietreader.tts.domain.model.ChapterAudioCacheState
import com.vietreader.tts.domain.model.VieNeuCacheRetentionPolicy
import com.vietreader.tts.domain.model.VoiceCatalog
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.text.VietnameseTextSegmenter
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Offline Neural AI TTS Controller powered by `k2-fsa/sherpa-onnx` (Piper VITS `.onnx` models)
 * and `android.media.AudioTrack`.
 *
 * Features:
 * - Single-instance native model management with strict `release()` on voice switch / shutdown to prevent OOM
 * - Background `AudioTrack` streaming in 40ms PCM frames for instant pause/stop responsiveness
 * - Look-ahead **Pre-fetching** (`prefetchSentence`) synthesizing sentence `N + 1` into RAM while
 *   sentence `N` is playing on `AudioTrack` for zero-latency transitions between sentences
 * - Synchronized word-span highlighting (`onWordRange`) aligned to actual PCM sample playback progress.
 */
class SherpaOnnxTtsController(
    private val modelManager: AiVoiceModelManager,
    private val textSanitizer: (String, Boolean) -> String,
    private val getSentencePauseMs: () -> Long = { 350L },
    private val shouldPrewarmNextChapter: () -> Boolean = { false },
    private val loadNextChapterSentences: (suspend (bookId: String, nextChapterNumber: Int) -> List<String>?)? = null
) {

    companion object {
        private const val TAG = "SherpaOnnxTtsController"
        private const val MAX_PREFETCH_CACHE_SIZE = 4
        private const val MAX_PREVIEW_CACHE_SIZE = 10
        private const val DUAL_ENGINE_BRIDGE_MS = 40
        private const val EDGE_FADE_MS = 8
    }

    data class PrefetchTarget(
        val sentenceIndex: Int,
        val rawText: String
    )

    private class StreamingAudioBuffer(val sampleRate: Int) {
        private val lock = Any()
        private val chunks = ArrayList<FloatArray>()
        private val signal = MutableStateFlow(0)

        @Volatile
        var isCompleted: Boolean = false
            private set

        @Volatile
        var isAborted: Boolean = false
            private set

        @Volatile
        var totalSamples: Int = 0
            private set

        fun append(chunk: FloatArray) {
            if (chunk.isEmpty() || isAborted) return
            synchronized(lock) {
                chunks.add(chunk)
                totalSamples += chunk.size
            }
            signal.update { it + 1 }
        }

        fun markCompleted() {
            isCompleted = true
            signal.update { it + 1 }
        }

        fun markAborted() {
            isAborted = true
            signal.update { it + 1 }
        }

        suspend fun awaitPrebuffer(minSamples: Int, isCancelled: () -> Boolean): Boolean {
            while (true) {
                if (isCancelled() || isAborted) return false
                if (isCompleted || totalSamples >= minSamples) return true
                val cur = signal.value
                signal.first { it != cur || isCompleted || isAborted || isCancelled() }
            }
        }

        fun pollChunk(index: Int): FloatArray? {
            synchronized(lock) {
                if (index < chunks.size) return chunks[index]
            }
            return null
        }

        fun isFinished(): Boolean = isCompleted || isAborted

        suspend fun awaitChunk(index: Int, isCancelled: () -> Boolean): FloatArray? {
            while (true) {
                if (isCancelled()) return null
                synchronized(lock) {
                    if (index < chunks.size) return chunks[index]
                    if (isCompleted || isAborted) return null
                }
                val cur = signal.value
                signal.first { it != cur || isCompleted || isAborted || isCancelled() }
            }
        }
    }

    private data class SynthesizedAudio(
        val samples: FloatArray,
        val sampleRate: Int
    )

    private val synthExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            // Keep ONNX synthesis prioritized cleanly even when screen turns off / app backgrounds
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            runnable.run()
        }, "SherpaOnnx-SynthThread").apply {
            priority = Thread.MAX_PRIORITY
        }
    }
    private val synthDispatcher = synthExecutor.asCoroutineDispatcher()
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val synthMutex = Mutex()

    private var offlineTts: OfflineTts? = null
    private var englishKittenTts: OfflineTts? = null
    private var vieNeuEngine: VieNeuV3TurboEngine? = null
    private val vieNeuPresetBank by lazy { VieNeuPresetVoiceBank(modelManager.appContext) }
    @Volatile
    private var loadedVoiceId: String? = null
    @Volatile
    private var loadedPackageKey: String? = null
    val currentLoadedVoiceId: String?
        get() = loadedVoiceId

    private val prefetchCache = ConcurrentHashMap<String, SynthesizedAudio>()
    private val vieNeuStreamCache = ConcurrentHashMap<String, StreamingAudioBuffer>()
    private val prefetchInsertOrder = ArrayDeque<String>()
    private val previewAudioCache = ConcurrentHashMap<String, SynthesizedAudio>()
    private val previewInsertOrder = ArrayDeque<String>()
    private val utteranceGenCounter = AtomicLong(0L)
    private val prefetchGenCounter = AtomicLong(0L)
    @Volatile
    private var activeUtteranceGen: Long = 0L
    @Volatile
    private var activePrefetchGen: Long = 0L
    @Volatile
    private var activePrefetchKey: String? = null
    @Volatile
    private var activePlayingVieNeuKey: String? = null
    @Volatile
    private var queuedPrefetchTargets: List<PrefetchTarget> = emptyList()
    @Volatile
    private var queuedPrefetchVoiceId: String = ""
    @Volatile
    private var queuedPrefetchSpeed: Float = 1.0f
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    private var reusableTrack: AudioTrack? = null
    private var reusableTrackSampleRate: Int = 0
    private var reusableTrackSpeed: Float = 1.0f
    private var reusableTrackPitch: Float = 1.0f
    private var reusableTrackIdleJob: Job? = null
    private val audioTrackLock = Any()
    private var activeSpeakJob: Job? = null
    private var activePrefetchJob: Job? = null

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    val isAnySpeaking: Boolean
        get() = _isSpeaking.value || vieNeuAudiobookPlayer.isPlayingAudio.value

    var onSentenceStart: ((Int) -> Unit)? = null
    var onSentenceDone: ((Int) -> Unit)? = null
    var onError: ((Int, String) -> Unit)? = null
    var onWordRange: ((sentenceIndex: Int, start: Int, end: Int) -> Unit)? = null
    var onReadyForPrefetchNext: ((currentSentenceIndex: Int, voiceId: String, speed: Float) -> Unit)? = null
    var onVieNeuSentenceActive: ((Int) -> Unit)? = null
    var onVieNeuChapterCompleted: (() -> Unit)? = null

    private val powerManager: PowerManager? by lazy {
        modelManager.appContext.getSystemService(android.content.Context.POWER_SERVICE) as? PowerManager
    }

    private fun readDeviceThermalStatus(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else {
            0
        }
    }

    private val vieNeuChapterCache: VieNeuChapterAudioCache by lazy {
        VieNeuChapterAudioCache(File(modelManager.appContext.cacheDir, "vieneu_chapter_audio"))
    }

    private val vieNeuAudiobookPlayer: VieNeuAudiobookPlayer by lazy {
        VieNeuAudiobookPlayer(
            cache = vieNeuChapterCache,
            controllerScope = controllerScope,
            synthesize48k = { voiceId, sanitizedText, isCancelled ->
                val item = VoiceCatalog.defaultAiVoiceItems.find { it.id == voiceId }
                val presetKey = item?.presetVoiceKey ?: "Hải Đăng"
                withContext(synthDispatcher) {
                    synthMutex.withLock {
                        if (isCancelled()) return@withLock null
                        ensureVieNeuLoadedLocked(voiceId)
                            ?.synthesize(sanitizedText, presetKey, isCancelled)
                    }
                }
            },
            textSanitizer = { raw -> textSanitizer(raw, false) },
            getSentencePauseMs = getSentencePauseMs,
            shouldPrewarmNextChapter = shouldPrewarmNextChapter,
            loadNextChapterSentences = loadNextChapterSentences,
            getThermalStatus = { readDeviceThermalStatus() }
        ).apply {
            onSentenceActive = { idx -> onVieNeuSentenceActive?.invoke(idx) }
            onWordRange = { idx, start, end -> this@SherpaOnnxTtsController.onWordRange?.invoke(idx, start, end) }
            onChapterCompleted = { onVieNeuChapterCompleted?.invoke() }
            onError = { idx, msg -> this@SherpaOnnxTtsController.onError?.invoke(idx, msg) }
        }
    }

    val vieNeuCacheState: StateFlow<ChapterAudioCacheState>
        get() = vieNeuAudiobookPlayer.cacheState

    fun startVieNeuChapterPlayback(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>,
        startSentenceIndex: Int,
        speed: Float,
        pitch: Float
    ) {
        activeUtteranceGen = utteranceGenCounter.incrementAndGet()
        activePrefetchGen = prefetchGenCounter.incrementAndGet()
        activePlayingVieNeuKey = null
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        activePrefetchJob?.cancel()
        activePrefetchJob = null
        stopActiveAudioOnly()
        releaseReusableTrack()

        vieNeuAudiobookPlayer.startPlayback(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            rawSentences = rawSentences,
            startSentenceIndex = startSentenceIndex,
            speed = speed,
            pitch = pitch
        )
    }

    fun updateVieNeuSpeedAndPitch(speed: Float, pitch: Float) {
        vieNeuAudiobookPlayer.updateSpeedAndPitch(speed, pitch)
    }

    fun startVieNeuPreRender(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>,
        priorityStartIndex: Int
    ) {
        vieNeuAudiobookPlayer.startChapterPreRender(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            rawSentences = rawSentences,
            priorityStartIndex = priorityStartIndex
        )
    }

    fun startVieNeuBatchPreRender(
        bookId: String,
        startChapterNumber: Int,
        chapterCount: Int,
        voiceId: String,
        firstChapterRawSentences: List<String>,
        priorityStartIndex: Int
    ) {
        vieNeuAudiobookPlayer.startBatchPreRender(
            bookId = bookId,
            startChapterNumber = startChapterNumber,
            chapterCount = chapterCount,
            voiceId = voiceId,
            firstChapterRawSentences = firstChapterRawSentences,
            priorityStartIndex = priorityStartIndex
        )
    }

    fun cancelVieNeuPreRender() {
        vieNeuAudiobookPlayer.cancelChapterPreRender()
    }

    fun refreshVieNeuCacheState(
        isVieNeuActive: Boolean,
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>
    ) {
        vieNeuAudiobookPlayer.refreshChapterCacheState(
            isVieNeuActive = isVieNeuActive,
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            rawSentences = rawSentences
        )
    }

    fun deleteBookAudioCache(bookId: String) {
        controllerScope.launch(Dispatchers.IO) {
            vieNeuChapterCache.deleteBookCache(bookId)
        }
    }

    fun pruneVieNeuCacheForPolicy(
        bookId: String,
        currentChapterNumber: Int,
        voiceId: String,
        policy: VieNeuCacheRetentionPolicy
    ) {
        controllerScope.launch(Dispatchers.IO) {
            vieNeuChapterCache.pruneChaptersForPolicy(
                bookId = bookId,
                currentChapterNumber = currentChapterNumber,
                voiceId = voiceId,
                policy = policy
            )
        }
    }

    suspend fun getVieNeuCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        vieNeuChapterCache.getTotalCacheSizeBytes()
    }

    suspend fun clearVieNeuAudioCache() {
        vieNeuAudiobookPlayer.stopPlayback(keepExplicitPreRender = false)
        withContext(Dispatchers.IO) {
            vieNeuChapterCache.clearAll()
        }
        clearStreamCache()
    }

    suspend fun exportVieNeuChapterToWav(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>,
        outputStream: OutputStream
    ): Boolean = withContext(Dispatchers.IO) {
        val entries = ArrayList<Pair<Int, String>>(rawSentences.size)
        for (i in rawSentences.indices) {
            val sanitized = textSanitizer(rawSentences[i], false).trim()
            if (sanitized.isNotBlank() && sanitized.any { it.isLetterOrDigit() }) {
                entries.add(i to sanitized)
            }
        }
        vieNeuChapterCache.exportChapterToWavStream(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            speakableEntries = entries,
            sentencePauseMs = getSentencePauseMs(),
            outputStream = outputStream
        )
    }

    /**
     * Speaks [rawText] using the downloaded AI model [voiceId].
     * Automatically uses pre-fetched audio from RAM if sentence [sentenceIndex] was pre-synthesized.
     */
    fun speakSentence(
        sentenceIndex: Int,
        rawText: String,
        voiceId: String,
        speed: Float = 1.0f,
        pitch: Float = 1.0f
    ) {
        vieNeuAudiobookPlayer.stopPlayback(keepExplicitPreRender = false)
        val gen = utteranceGenCounter.incrementAndGet()
        activeUtteranceGen = gen
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        stopActiveAudioOnly()

        val voiceItem = VoiceCatalog.defaultAiVoiceItems.find { it.id == voiceId }
        val isVieNeu = voiceItem?.engineType == AiVoiceEngineType.VIENEU_V3_TURBO
        val applyEnglishFallback = !isVieNeu && voiceItem?.engineType != AiVoiceEngineType.KITTEN_EN
        val sanitized = textSanitizer(rawText, applyEnglishFallback).trim()
        val hasSpeakable = if (isVieNeu) {
            sanitized.any { it.isLetterOrDigit() }
        } else {
            sanitized.any { it.isLetter() }
        }
        if (sanitized.isBlank() || !hasSpeakable) {
            onSentenceStart?.invoke(sentenceIndex)
            controllerScope.launch {
                kotlinx.coroutines.delay(300L)
                if (activeUtteranceGen == gen) {
                    onSentenceDone?.invoke(sentenceIndex)
                }
            }
            return
        }

        val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
        val clampedPitch = pitch.coerceIn(0.6f, 1.6f)
        val effectiveSynthesisSpeed = if (isVieNeu) 1.0f else clampedSpeed
        val cacheKey = buildCacheKey(voiceId, effectiveSynthesisSpeed, sanitized)

        activeSpeakJob = controllerScope.launch {
            try {
                if (isVieNeu) {
                    if (sentenceIndex < 0) {
                        val cachedPreview = previewAudioCache[cacheKey]
                        if (cachedPreview != null && cachedPreview.samples.isNotEmpty()) {
                            ensureActive()
                            if (activeUtteranceGen != gen) return@launch
                            playPcmSamples(
                                sentenceIndex = sentenceIndex,
                                originalText = rawText,
                                audio = cachedPreview,
                                speed = clampedSpeed,
                                applySpeedOnTrack = true,
                                pitch = clampedPitch,
                                gen = gen
                            )
                            return@launch
                        }
                    }
                    activePlayingVieNeuKey = cacheKey
                    val cachedStream = vieNeuStreamCache.remove(cacheKey)
                    if (cachedStream != null && !cachedStream.isAborted) {
                        ensureActive()
                        if (activeUtteranceGen != gen) return@launch
                        val playedCleanly = playVieNeuBuffer(
                            buffer = cachedStream,
                            producerJob = null,
                            sentenceIndex = sentenceIndex,
                            originalText = rawText,
                            sanitizedText = sanitized,
                            voiceId = voiceId,
                            speed = clampedSpeed,
                            pitch = clampedPitch,
                            gen = gen
                        )
                        if (playedCleanly || activeUtteranceGen != gen) {
                            return@launch
                        }
                        Log.w(TAG, "Prefetched VieNeu buffer aborted mid-playback at sentence $sentenceIndex -> falling back to live streaming")
                    }

                    // Cache miss (or aborted prefetch buffer): cancel any background prefetch so synthMutex frees immediately
                    if (activePrefetchJob != null) {
                        activePrefetchGen = prefetchGenCounter.incrementAndGet()
                        activePrefetchJob?.cancel()
                        activePrefetchJob = null
                        activePrefetchKey = null
                    }
                    playVieNeuStreaming(
                        sentenceIndex = sentenceIndex,
                        originalText = rawText,
                        sanitizedText = sanitized,
                        voiceId = voiceId,
                        voiceItem = voiceItem,
                        speed = clampedSpeed,
                        pitch = clampedPitch,
                        gen = gen
                    )
                    return@launch
                }

                // 1. Fast path for Sherpa VITS/Kitten: play immediately if already in RAM cache
                val cachedAudio = prefetchCache.remove(cacheKey)
                if (cachedAudio != null) {
                    ensureActive()
                    if (activeUtteranceGen != gen) return@launch
                    if (sentenceIndex >= 0) {
                        onReadyForPrefetchNext?.invoke(sentenceIndex, voiceId, clampedSpeed)
                    }
                    playPcmSamples(
                        sentenceIndex = sentenceIndex,
                        originalText = rawText,
                        audio = cachedAudio,
                        speed = clampedSpeed,
                        applySpeedOnTrack = false,
                        pitch = clampedPitch,
                        gen = gen
                    )
                    return@launch
                }

                // 2. Do not stall playback behind an unrelated background prefetch (N+2 / N+3)
                val inFlightForThisSentence = activePrefetchKey == cacheKey
                if (!inFlightForThisSentence && activePrefetchJob != null) {
                    activePrefetchGen = prefetchGenCounter.incrementAndGet()
                    activePrefetchJob?.cancel()
                    activePrefetchJob = null
                    activePrefetchKey = null
                }

                val audio = synthesizeInternal(
                    voiceId = voiceId,
                    voiceItem = voiceItem,
                    rawText = rawText,
                    sanitizedText = sanitized,
                    speed = effectiveSynthesisSpeed,
                    cacheKey = cacheKey,
                    isCancelledCheck = { activeUtteranceGen != gen }
                )
                if (audio == null) {
                    if (activeUtteranceGen == gen) {
                        Log.w(TAG, "AI TTS returned empty/null audio for sentence $sentenceIndex -> advancing")
                        onSentenceDone?.invoke(sentenceIndex)
                    }
                    return@launch
                }

                ensureActive()
                if (activeUtteranceGen != gen) return@launch

                if (sentenceIndex >= 0) {
                    onReadyForPrefetchNext?.invoke(sentenceIndex, voiceId, clampedSpeed)
                }

                playPcmSamples(
                    sentenceIndex = sentenceIndex,
                    originalText = rawText,
                    audio = audio,
                    speed = clampedSpeed,
                    applySpeedOnTrack = false,
                    pitch = clampedPitch,
                    gen = gen
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Error in AI TTS speakSentence($sentenceIndex, $voiceId)", e)
                _isSpeaking.value = false
                if (activeUtteranceGen == gen) {
                    onError?.invoke(sentenceIndex, e.message ?: "Lỗi tổng hợp giọng AI")
                }
            }
        }
    }

    /**
     * Pre-synthesizes upcoming sentences (`N + 1` .. `N + 3`) in the background while sentence `N`
     * is playing through `AudioTrack`, preventing pauses when a short sentence precedes a long one.
     */
    fun prefetchSentences(
        targets: List<PrefetchTarget>,
        voiceId: String,
        speed: Float
    ) {
        if (targets.isEmpty()) return
        val voiceItem = VoiceCatalog.defaultAiVoiceItems.find { it.id == voiceId }
        val isVieNeu = voiceItem?.engineType == AiVoiceEngineType.VIENEU_V3_TURBO
        val applyEnglishFallback = !isVieNeu && voiceItem?.engineType != AiVoiceEngineType.KITTEN_EN
        val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
        val effectiveSynthesisSpeed = if (isVieNeu) 1.0f else clampedSpeed

        queuedPrefetchTargets = targets
        queuedPrefetchVoiceId = voiceId
        queuedPrefetchSpeed = speed

        val targetKeys = HashSet<String>(targets.size * 2)
        var firstUncachedKey: String? = null
        for (target in targets) {
            val sanitized = textSanitizer(target.rawText, applyEnglishFallback).trim()
            val hasSpeakable = if (isVieNeu) {
                sanitized.any { it.isLetterOrDigit() }
            } else {
                sanitized.any { it.isLetter() }
            }
            if (sanitized.isBlank() || !hasSpeakable) continue
            val key = buildCacheKey(voiceId, effectiveSynthesisSpeed, sanitized)
            targetKeys.add(key)
            val alreadyCompleted = if (isVieNeu) {
                val buf = vieNeuStreamCache[key]
                buf != null && buf.isCompleted && !buf.isAborted
            } else {
                prefetchCache.containsKey(key)
            }
            if (!alreadyCompleted && firstUncachedKey == null) {
                firstUncachedKey = key
            }
        }
        if (firstUncachedKey == null) return

        // Avoid cancelling an in-flight prefetch that is already synthesizing ANY upcoming sentence
        // in targets (even if its partial StreamingAudioBuffer is already in vieNeuStreamCache!) or
        // the sentence currently playing on AudioTrack.
        val currentPrefetchKey = activePrefetchKey
        if (activePrefetchJob?.isActive == true &&
            currentPrefetchKey != null &&
            (currentPrefetchKey == firstUncachedKey ||
                currentPrefetchKey in targetKeys ||
                currentPrefetchKey == activePlayingVieNeuKey)
        ) {
            return
        }

        activePrefetchJob?.cancel()
        val pfGen = prefetchGenCounter.incrementAndGet()
        activePrefetchGen = pfGen
        activePrefetchJob = controllerScope.launch {
            val attemptedKeys = HashSet<String>()
            while (activePrefetchGen == pfGen) {
                val currentTargets = queuedPrefetchTargets
                if (queuedPrefetchVoiceId != voiceId) break

                var nextItem: Triple<PrefetchTarget, String, String>? = null
                for (candidate in currentTargets) {
                    val sanitizedCand = textSanitizer(candidate.rawText, applyEnglishFallback).trim()
                    val speakableCand = if (isVieNeu) {
                        sanitizedCand.any { it.isLetterOrDigit() }
                    } else {
                        sanitizedCand.any { it.isLetter() }
                    }
                    if (sanitizedCand.isBlank() || !speakableCand) continue
                    val candKey = buildCacheKey(voiceId, effectiveSynthesisSpeed, sanitizedCand)
                    if (candKey == activePlayingVieNeuKey || candKey in attemptedKeys) continue
                    val alreadyCachedCand = if (isVieNeu) {
                        val existing = vieNeuStreamCache[candKey]
                        existing != null && !existing.isAborted
                    } else {
                        prefetchCache.containsKey(candKey)
                    }
                    if (!alreadyCachedCand) {
                        nextItem = Triple(candidate, sanitizedCand, candKey)
                        break
                    }
                }
                if (nextItem == null) break
                val (target, sanitized, cacheKey) = nextItem
                val isDeepLookahead = currentTargets.firstOrNull()?.sentenceIndex != target.sentenceIndex
                if (isVieNeu && isDeepLookahead && (vieNeuEngine?.currentRtfEstimate ?: 0.85f) > 1.08f) {
                    // When device is thermally throttled (RTF > 1.08), keep N+1 warm and skip N+2 lookahead.
                    break
                }
                attemptedKeys.add(cacheKey)

                if (isVieNeu) {
                    activePrefetchKey = cacheKey
                    val streamBuf = StreamingAudioBuffer(VieNeuV3TurboEngine.SAMPLE_RATE)
                    prefetchCachePutStream(cacheKey, streamBuf)

                    var completed = false
                    try {
                        withContext(synthDispatcher) {
                            synthMutex.withLock {
                                if (activePrefetchGen != pfGen) return@withLock
                                val engine = ensureVieNeuLoadedLocked(voiceId) ?: return@withLock
                                val presetKey = voiceItem?.presetVoiceKey ?: "Hải Đăng"
                                engine.synthesizeStreaming(
                                    text = sanitized,
                                    presetKey = presetKey,
                                    isCancelled = { activePrefetchGen != pfGen || streamBuf.isAborted }
                                ) { pcm ->
                                    streamBuf.append(pcm)
                                }
                                if (activePrefetchGen == pfGen && !streamBuf.isAborted) {
                                    completed = true
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "VieNeu stream prefetch failed for sentence ${target.sentenceIndex}: ${e.message}")
                    } finally {
                        if (completed) {
                            streamBuf.markCompleted()
                            Log.d(
                                TAG,
                                "Prefetched VieNeu sentence ${target.sentenceIndex} (${streamBuf.totalSamples} samples) into stream RAM"
                            )
                        } else {
                            // Always clean up partial buffer on cancellation or failure so a zombie incomplete
                            // StreamingAudioBuffer can never remain in vieNeuStreamCache and hang awaitChunk().
                            streamBuf.markAborted()
                            vieNeuStreamCache.remove(cacheKey, streamBuf)
                        }
                    }
                    continue
                }

                if (prefetchCache.containsKey(cacheKey)) continue
                activePrefetchKey = cacheKey
                runCatching {
                    val audio = synthesizeInternal(
                        voiceId = voiceId,
                        voiceItem = voiceItem,
                        rawText = target.rawText,
                        sanitizedText = sanitized,
                        speed = effectiveSynthesisSpeed,
                        cacheKey = cacheKey,
                        isCancelledCheck = { activePrefetchGen != pfGen },
                        storeInPrefetchCache = true
                    )
                    if (audio != null && audio.samples.isNotEmpty()) {
                        Log.d(
                            TAG,
                            "Prefetched sentence ${target.sentenceIndex} (${audio.samples.size} samples) into RAM"
                        )
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Prefetch failed for sentence ${target.sentenceIndex}: ${err.message}")
                }
            }
            if (activePrefetchGen == pfGen) {
                activePrefetchKey = null
            }
        }
    }

    /**
     * Convenience wrapper to prefetch a single upcoming sentence.
     */
    fun prefetchSentence(
        sentenceIndex: Int,
        rawText: String,
        voiceId: String,
        speed: Float
    ) {
        prefetchSentences(
            targets = listOf(PrefetchTarget(sentenceIndex, rawText)),
            voiceId = voiceId,
            speed = speed
        )
    }

    private suspend fun synthesizeInternal(
        voiceId: String,
        voiceItem: VoiceItem?,
        rawText: String,
        sanitizedText: String,
        speed: Float,
        cacheKey: String,
        isCancelledCheck: () -> Boolean,
        storeInPrefetchCache: Boolean = false
    ): SynthesizedAudio? = withContext(synthDispatcher) {
        synthMutex.withLock {
            if (isCancelledCheck()) return@withLock null
            // Single-flight deduplication: if an in-flight prefetch just completed for this exact cacheKey,
            // return it immediately without running ONNX inference a second time!
            if (!storeInPrefetchCache) {
                prefetchCache.remove(cacheKey)?.let { return@withLock it }
            } else if (prefetchCache.containsKey(cacheKey)) {
                return@withLock prefetchCache[cacheKey]
            }

            val result: SynthesizedAudio? = if (voiceItem?.engineType == AiVoiceEngineType.VIENEU_V3_TURBO) {
                val engine = ensureVieNeuLoadedLocked(voiceId) ?: return@withLock null
                if (isCancelledCheck()) return@withLock null
                val presetKey = voiceItem.presetVoiceKey ?: "Hải Đăng"
                val samples = engine.synthesize(
                    text = sanitizedText,
                    presetKey = presetKey,
                    isCancelled = isCancelledCheck
                )
                if (samples.isEmpty()) {
                    null
                } else {
                    SynthesizedAudio(
                        samples = samples,
                        sampleRate = VieNeuV3TurboEngine.SAMPLE_RATE
                    )
                }
            } else if (voiceItem?.engineType == AiVoiceEngineType.KITTEN_EN) {
                val kitten = ensureEnglishKittenLoadedLocked() ?: return@withLock null
                if (isCancelledCheck()) return@withLock null
                val generated = kitten.generate(
                    text = ensureTerminalPunctuation(sanitizedText),
                    sid = voiceItem.speakerId,
                    speed = speed
                )
                if (generated.samples.isEmpty()) {
                    null
                } else {
                    SynthesizedAudio(
                        samples = generated.samples,
                        sampleRate = generated.sampleRate.coerceAtLeast(16000)
                    )
                }
            } else {
                val engine = ensureModelLoadedLocked(voiceId, voiceItem) ?: return@withLock null
                if (isCancelledCheck()) return@withLock null

                val speakerId = voiceItem?.speakerId ?: 0
                val lengthScale = (voiceItem?.defaultLengthScale ?: 1.0f).coerceIn(0.5f, 2.0f)
                val effectiveSpeed = (speed / lengthScale).coerceIn(0.5f, 2.5f)

                val dualSegments = if (
                    EnglishPhoneticNormalizer.isDictionaryLoaded() &&
                    modelManager.isKittenPackageInstalled(VoiceCatalog.KITTEN_EN_PACKAGE_ID)
                ) {
                    EnglishSegmentDetector.splitForDualEngine(
                        text = rawText,
                        dictionaryLookup = EnglishPhoneticNormalizer::hasDictionaryWord
                    )
                } else {
                    emptyList()
                }

                val hasEnglishSegment = dualSegments.any { it.isEnglish }
                val kitten = if (hasEnglishSegment) ensureEnglishKittenLoadedLocked() else null

                if (hasEnglishSegment && kitten != null) {
                    synthesizeDualEngineSegments(
                        segments = dualSegments,
                        viEngine = engine,
                        viSpeakerId = speakerId,
                        viEffectiveSpeed = effectiveSpeed,
                        enEngine = kitten,
                        enSpeed = speed,
                        isCancelledCheck = isCancelledCheck
                    )
                } else {
                    val generated = engine.generate(
                        text = ensureTerminalPunctuation(sanitizedText),
                        sid = speakerId,
                        speed = effectiveSpeed
                    )
                    if (generated.samples.isEmpty()) {
                        null
                    } else {
                        SynthesizedAudio(
                            samples = generated.samples,
                            sampleRate = generated.sampleRate.coerceAtLeast(16000)
                        )
                    }
                }
            }

            if (result != null && storeInPrefetchCache && !isCancelledCheck()) {
                synchronized(prefetchInsertOrder) {
                    evictOldestPrefetchEntryIfNeeded()
                    prefetchCache[cacheKey] = result
                    prefetchInsertOrder.remove(cacheKey)
                    prefetchInsertOrder.addLast(cacheKey)
                }
            }
            result
        }
    }

    private fun synthesizeDualEngineSegments(
        segments: List<EnglishSegmentDetector.SpeechSegment>,
        viEngine: OfflineTts,
        viSpeakerId: Int,
        viEffectiveSpeed: Float,
        enEngine: OfflineTts,
        enSpeed: Float,
        isCancelledCheck: () -> Boolean
    ): SynthesizedAudio? {
        data class RawPiece(val samples: FloatArray, val sampleRate: Int, val isEnglish: Boolean)

        val pieces = ArrayList<RawPiece>(segments.size)
        for (segment in segments) {
            if (isCancelledCheck()) return null
            val clean = textSanitizer(segment.text, !segment.isEnglish).trim()
            if (clean.isBlank() || clean.none { it.isLetterOrDigit() }) continue

            val generated = if (segment.isEnglish) {
                enEngine.generate(
                    text = ensureTerminalPunctuation(clean),
                    sid = 0,
                    speed = enSpeed
                )
            } else {
                viEngine.generate(
                    text = ensureTerminalPunctuation(clean),
                    sid = viSpeakerId,
                    speed = viEffectiveSpeed
                )
            }
            if (generated.samples.isNotEmpty()) {
                pieces.add(
                    RawPiece(
                        samples = generated.samples,
                        sampleRate = generated.sampleRate.coerceAtLeast(16000),
                        isEnglish = segment.isEnglish
                    )
                )
            }
        }
        if (pieces.isEmpty()) return null

        val targetRate = pieces.firstOrNull { !it.isEnglish }?.sampleRate ?: pieces.first().sampleRate
        val viRmsValues = pieces.filter { !it.isEnglish }.map { computeRms(it.samples) }.filter { it > 1e-4f }
        val targetViRms = if (viRmsValues.isNotEmpty()) viRmsValues.average().toFloat() else 0f

        val processed = pieces.map { piece ->
            var pcm = if (piece.sampleRate != targetRate) {
                resampleLinear(piece.samples, piece.sampleRate, targetRate)
            } else {
                piece.samples.copyOf()
            }
            if (piece.isEnglish && targetViRms > 0f) {
                val enRms = computeRms(pcm)
                if (enRms > 1e-4f) {
                    val gain = (targetViRms / enRms).coerceIn(0.6f, 1.6f)
                    for (i in pcm.indices) {
                        pcm[i] = (pcm[i] * gain).coerceIn(-1f, 1f)
                    }
                }
            }
            applyEdgeFade(pcm, ((targetRate * EDGE_FADE_MS) / 1000).coerceAtLeast(1))
            pcm
        }

        val bridgeSamples = ((targetRate * DUAL_ENGINE_BRIDGE_MS) / 1000).coerceAtLeast(1)
        val totalLen = processed.sumOf { it.size } + bridgeSamples * (processed.size - 1).coerceAtLeast(0)
        val merged = FloatArray(totalLen)
        var offset = 0
        for (idx in processed.indices) {
            val chunk = processed[idx]
            System.arraycopy(chunk, 0, merged, offset, chunk.size)
            offset += chunk.size
            if (idx < processed.lastIndex) {
                offset += bridgeSamples
            }
        }
        return SynthesizedAudio(samples = merged, sampleRate = targetRate)
    }

    private fun computeRms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in samples) {
            sumSq += s * s
        }
        return sqrt(sumSq / samples.size).toFloat()
    }

    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate == dstRate) return input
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

    private fun applyEdgeFade(samples: FloatArray, fadeSamples: Int) {
        val fade = minOf(fadeSamples, samples.size / 2)
        if (fade <= 1) return
        for (i in 0 until fade) {
            val gain = i.toFloat() / fade.toFloat()
            samples[i] *= gain
            samples[samples.lastIndex - i] *= gain
        }
    }

    /**
     * Ensures the input text ends with a sentence-ending punctuation mark so `espeak-ng` /
     * `piper-phonemize` flushes the final phoneme clause completely without dropping trailing words.
     */
    private fun ensureTerminalPunctuation(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed
        val lastChar = trimmed.last()
        return if (lastChar == '.' || lastChar == '!' || lastChar == '?') {
            "$trimmed "
        } else {
            "$trimmed. "
        }
    }

    private suspend fun ensureEnglishKittenLoadedLocked(): OfflineTts? {
        englishKittenTts?.let { return it }
        releaseVieNeuLocked()

        if (!modelManager.isKittenPackageInstalled(VoiceCatalog.KITTEN_EN_PACKAGE_ID)) {
            return null
        }
        val files = modelManager.getKittenFiles(VoiceCatalog.KITTEN_EN_PACKAGE_ID) ?: return null
        modelManager.ensureSharedAssetsReady().getOrElse { err ->
            Log.e(TAG, "Failed preparing espeak-ng-data for KittenTTS", err)
            return null
        }

        return try {
            val kittenConfig = OfflineTtsKittenModelConfig(
                model = files.model.absolutePath,
                voices = files.voices.absolutePath,
                tokens = files.tokens.absolutePath,
                dataDir = files.dataDir.absolutePath,
                lengthScale = 1.0f
            )
            val modelConfig = OfflineTtsModelConfig(
                kitten = kittenConfig,
                numThreads = 2,
                debug = false,
                provider = "cpu"
            )
            val config = OfflineTtsConfig(
                model = modelConfig,
                ruleFsts = "",
                ruleFars = "",
                maxNumSentences = 1,
                silenceScale = 0.2f
            )
            Log.i(TAG, "Loading Sherpa-ONNX KittenTTS English helper (${files.model.length() / 1048576} MB)...")
            val instance = OfflineTts(assetManager = null, config = config)
            englishKittenTts = instance
            instance
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Log.e(TAG, "Failed to instantiate KittenTTS English helper", err)
            null
        }
    }

    private fun ensureVieNeuLoadedLocked(voiceId: String): VieNeuV3TurboEngine? {
        vieNeuEngine?.let { existing ->
            loadedVoiceId = voiceId
            loadedPackageKey = VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID
            return existing
        }

        // Release Sherpa Piper/Kitten models before loading VieNeu-TTS v3 Turbo (~350MB runtime RAM)
        releasePrimaryTtsLocked()
        releaseEnglishKittenLocked()

        if (!modelManager.isVieNeuPackageInstalled(VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID)) {
            Log.e(TAG, "VieNeu-TTS v3 Turbo package missing or failed integrity check")
            return null
        }

        return try {
            val engine = VieNeuV3TurboEngine(
                modelDir = modelManager.getVieNeuDir(VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID),
                presetVoiceBank = vieNeuPresetBank
            )
            vieNeuEngine = engine
            loadedVoiceId = voiceId
            loadedPackageKey = VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID
            prefetchCache.clear()
            engine
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Log.e(TAG, "Failed to initialize VieNeuV3TurboEngine for $voiceId", err)
            null
        }
    }

    private suspend fun ensureModelLoadedLocked(
        voiceId: String,
        voiceItem: VoiceItem?
    ): OfflineTts? {
        val packageKey = voiceItem?.storageKey ?: voiceId
        if (loadedPackageKey == packageKey && offlineTts != null) {
            loadedVoiceId = voiceId
            return offlineTts
        }

        // Release previously loaded primary/VieNeu model first so RAM never holds 2 Vietnamese ONNX models simultaneously
        releasePrimaryTtsLocked()
        releaseVieNeuLocked()

        val expectedMinBytes = voiceItem?.expectedMinBytes ?: 50_000_000L
        if (!modelManager.isModelInstalled(voiceId, expectedMinBytes)) {
            Log.e(TAG, "AI Model file missing or failed integrity check for $voiceId")
            return null
        }

        return try {
            val numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val modelFile = modelManager.getModelFile(voiceId)
            val (espeakDir, tokensFile) = modelManager.ensureSharedAssetsReady().getOrElse { err ->
                if (err is CancellationException) throw err
                Log.e(TAG, "Failed to prepare shared espeak-ng-data/tokens.txt", err)
                return null
            }
            val vitsConfig = OfflineTtsVitsModelConfig(
                model = modelFile.absolutePath,
                lexicon = "",
                tokens = tokensFile.absolutePath,
                dataDir = espeakDir.absolutePath,
                dictDir = "",
                noiseScale = 0.667f,
                noiseScaleW = 0.8f,
                lengthScale = 1.0f
            )
            Log.i(TAG, "Loading Sherpa-ONNX VITS package '$packageKey' (voice=$voiceId, sid=${voiceItem?.speakerId ?: 0}, ${modelFile.length() / 1048576} MB) with $numThreads threads...")
            val modelConfig = OfflineTtsModelConfig(
                vits = vitsConfig,
                numThreads = numThreads,
                debug = false,
                provider = "cpu"
            )

            val config = OfflineTtsConfig(
                model = modelConfig,
                ruleFsts = "",
                ruleFars = "",
                maxNumSentences = 1,
                silenceScale = 0.2f
            )
            val ttsInstance = OfflineTts(assetManager = null, config = config)
            offlineTts = ttsInstance
            loadedPackageKey = packageKey
            loadedVoiceId = voiceId
            prefetchCache.clear()
            ttsInstance
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Log.e(TAG, "Failed to instantiate OfflineTts for $voiceId", err)
            null
        }
    }

    private fun buildConfiguredAudioTrack(
        sampleRate: Int,
        speed: Float,
        applySpeedOnTrack: Boolean,
        pitch: Float
    ): AudioTrack {
        val minBufSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(sampleRate / 5)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBufSize * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val needSpeedParam = applySpeedOnTrack && kotlin.math.abs(speed - 1.0f) > 0.03f
        val needPitchParam = kotlin.math.abs(pitch - 1.0f) > 0.03f
        if (needSpeedParam || needPitchParam) {
            runCatching {
                track.playbackParams = PlaybackParams()
                    .setPitch(pitch)
                    .setSpeed(if (applySpeedOnTrack) speed else 1.0f)
            }.onFailure { err ->
                Log.w(TAG, "Failed setting PlaybackParams(speed=$speed, pitch=$pitch)", err)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val threshold = (sampleRate * 0.08f).toInt().coerceIn(512, track.bufferSizeInFrames)
                track.startThresholdInFrames = threshold
            }.onFailure { err ->
                Log.w(TAG, "Failed setting AudioTrack startThresholdInFrames", err)
            }
        }
        return track
    }

    private fun acquireOrBuildAudioTrack(
        sampleRate: Int,
        speed: Float,
        applySpeedOnTrack: Boolean,
        pitch: Float
    ): Pair<AudioTrack, Int> {
        val targetTrackSpeed = if (applySpeedOnTrack) speed else 1.0f
        val (candidate, matchesExisting) = synchronized(audioTrackLock) {
            reusableTrackIdleJob?.cancel()
            reusableTrackIdleJob = null
            val existing = reusableTrack
            reusableTrack = null
            val matches = existing != null &&
                reusableTrackSampleRate == sampleRate &&
                kotlin.math.abs(reusableTrackSpeed - targetTrackSpeed) < 0.01f &&
                kotlin.math.abs(reusableTrackPitch - pitch) < 0.01f
            existing to matches
        }
        if (candidate != null) {
            if (matchesExisting) {
                val reusedOk = runCatching {
                    candidate.pause()
                    candidate.flush()
                    candidate.play()
                    candidate.playState == AudioTrack.PLAYSTATE_PLAYING
                }.getOrDefault(false)
                if (reusedOk) {
                    val startHead = runCatching { candidate.playbackHeadPosition }.getOrDefault(0)
                    return candidate to startHead
                }
            }
            runCatching { candidate.release() }
        }
        val created = buildConfiguredAudioTrack(
            sampleRate = sampleRate,
            speed = speed,
            applySpeedOnTrack = applySpeedOnTrack,
            pitch = pitch
        )
        created.play()
        return created to 0
    }

    private fun parkReusableTrack(
        track: AudioTrack,
        sampleRate: Int,
        speed: Float,
        applySpeedOnTrack: Boolean,
        pitch: Float
    ): Boolean {
        val parkedOk = runCatching {
            track.pause()
            track.flush()
        }.isSuccess
        if (!parkedOk) return false

        val previous = synchronized(audioTrackLock) {
            reusableTrackIdleJob?.cancel()
            val prev = reusableTrack
            reusableTrack = track
            reusableTrackSampleRate = sampleRate
            reusableTrackSpeed = if (applySpeedOnTrack) speed else 1.0f
            reusableTrackPitch = pitch
            reusableTrackIdleJob = controllerScope.launch {
                kotlinx.coroutines.delay(8_000L)
                releaseReusableTrack()
            }
            prev
        }
        if (previous != null && previous !== track) {
            runCatching {
                previous.stop()
                previous.release()
            }
        }
        return true
    }

    private fun releaseReusableTrack() {
        val existing = synchronized(audioTrackLock) {
            reusableTrackIdleJob?.cancel()
            reusableTrackIdleJob = null
            val prev = reusableTrack
            reusableTrack = null
            prev
        }
        if (existing != null) {
            runCatching {
                existing.pause()
                existing.flush()
                existing.release()
            }
        }
    }

    private suspend fun finishAndFlushAudioTrack(
        track: AudioTrack,
        totalWrittenSamples: Int,
        sampleRate: Int,
        chunkSamples: Int,
        speed: Float,
        applySpeedOnTrack: Boolean,
        gen: Long,
        startHeadPosition: Int = 0,
        willReuseTrack: Boolean = false
    ) {
        if (totalWrittenSamples <= 0 || activeUtteranceGen != gen) return
        val tailSilenceSec = if (willReuseTrack) 0.045f else 0.10f
        val baseTailSamples = (sampleRate * tailSilenceSec).toInt().coerceAtLeast(512)
        val trackBufFrames = runCatching { track.bufferSizeInFrames }.getOrDefault(0)
        val tailSilenceSamples = if (willReuseTrack && trackBufFrames > 0) {
            maxOf(baseTailSamples, trackBufFrames + chunkSamples - totalWrittenSamples)
        } else {
            baseTailSamples
        }
        val silenceChunk = FloatArray(chunkSamples)
        var silenceWritten = 0
        while (silenceWritten < tailSilenceSamples && activeUtteranceGen == gen) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val toWrite = minOf(chunkSamples, tailSilenceSamples - silenceWritten)
            val written = track.write(silenceChunk, 0, toWrite, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) break
            silenceWritten += written
        }

        val targetFrames = startHeadPosition.toLong() + totalWrittenSamples.toLong()
        val speedDiv = if (applySpeedOnTrack) speed.coerceIn(0.5f, 2.5f) else 1.0f
        val maxWaitMs = (2000f / speedDiv).toLong().coerceIn(1000L, 3500L)
        var waitedMs = 0L
        while (activeUtteranceGen == gen && waitedMs < maxWaitMs) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val headPos = runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(targetFrames)
            if (headPos >= targetFrames) break
            kotlinx.coroutines.delay(12L)
            waitedMs += 12L
        }

        if (!willReuseTrack && activeUtteranceGen == gen) {
            // Allow AudioFlinger HAL mixer to flush the trailing silence cleanly before track.stop()/release()
            kotlinx.coroutines.delay(45L)
        }
    }

    private fun evictOldestPrefetchEntryIfNeeded() {
        while ((prefetchCache.size + vieNeuStreamCache.size) >= MAX_PREFETCH_CACHE_SIZE &&
            prefetchInsertOrder.isNotEmpty()
        ) {
            val oldestKey = prefetchInsertOrder.removeFirst()
            prefetchCache.remove(oldestKey)
            vieNeuStreamCache.remove(oldestKey)?.markAborted()
        }
    }

    private fun prefetchCachePutStream(cacheKey: String, buf: StreamingAudioBuffer) {
        synchronized(prefetchInsertOrder) {
            evictOldestPrefetchEntryIfNeeded()
            vieNeuStreamCache[cacheKey] = buf
            prefetchInsertOrder.remove(cacheKey)
            prefetchInsertOrder.addLast(cacheKey)
        }
    }

    private fun cachePreviewAudio(cacheKey: String, samples: FloatArray, sampleRate: Int) {
        if (samples.isEmpty()) return
        synchronized(previewInsertOrder) {
            while (previewAudioCache.size >= MAX_PREVIEW_CACHE_SIZE && previewInsertOrder.isNotEmpty()) {
                val oldest = previewInsertOrder.removeFirst()
                previewAudioCache.remove(oldest)
            }
            previewAudioCache[cacheKey] = SynthesizedAudio(samples = samples, sampleRate = sampleRate)
            previewInsertOrder.remove(cacheKey)
            previewInsertOrder.addLast(cacheKey)
        }
    }

    private fun clearStreamCache() {
        for ((_, buf) in vieNeuStreamCache) {
            buf.markAborted()
        }
        vieNeuStreamCache.clear()
        prefetchCache.clear()
        synchronized(prefetchInsertOrder) {
            prefetchInsertOrder.clear()
        }
    }

    private suspend fun playVieNeuStreaming(
        sentenceIndex: Int,
        originalText: String,
        sanitizedText: String,
        voiceId: String,
        voiceItem: VoiceItem?,
        speed: Float,
        pitch: Float,
        gen: Long
    ) {
        val streamBuf = StreamingAudioBuffer(VieNeuV3TurboEngine.SAMPLE_RATE)
        val isPreview = sentenceIndex < 0
        val previewCacheKey = if (isPreview) buildCacheKey(voiceId, 1.0f, sanitizedText) else null
        val producerJob = controllerScope.launch(synthDispatcher) {
            var completed = false
            val previewChunks = if (isPreview) ArrayList<FloatArray>() else null
            try {
                synthMutex.withLock {
                    if (activeUtteranceGen == gen) {
                        val engine = ensureVieNeuLoadedLocked(voiceId)
                        if (engine != null && activeUtteranceGen == gen) {
                            val presetKey = voiceItem?.presetVoiceKey ?: "Hải Đăng"
                            val decodeWindow = if (isPreview) {
                                VieNeuV3TurboEngine.PREVIEW_DECODE_WINDOW
                            } else {
                                25
                            }
                            engine.synthesizeStreaming(
                                text = sanitizedText,
                                presetKey = presetKey,
                                decodeWindow = decodeWindow,
                                isCancelled = { activeUtteranceGen != gen || streamBuf.isAborted }
                            ) { pcmChunk ->
                                streamBuf.append(pcmChunk)
                                previewChunks?.add(pcmChunk)
                            }
                            if (activeUtteranceGen == gen && !streamBuf.isAborted) {
                                completed = true
                            }
                        }
                    }
                }
                if (completed && previewCacheKey != null && previewChunks != null && previewChunks.isNotEmpty()) {
                    val total = previewChunks.sumOf { it.size }
                    val merged = FloatArray(total)
                    var pos = 0
                    for (c in previewChunks) {
                        System.arraycopy(c, 0, merged, pos, c.size)
                        pos += c.size
                    }
                    cachePreviewAudio(previewCacheKey, merged, VieNeuV3TurboEngine.SAMPLE_RATE)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "VieNeu streaming synthesis error on sentence $sentenceIndex: ${e.message}")
            } finally {
                if (completed) {
                    streamBuf.markCompleted()
                } else {
                    streamBuf.markAborted()
                }
            }
        }
        playVieNeuBuffer(
            buffer = streamBuf,
            producerJob = producerJob,
            sentenceIndex = sentenceIndex,
            originalText = originalText,
            sanitizedText = sanitizedText,
            voiceId = voiceId,
            speed = speed,
            pitch = pitch,
            gen = gen
        )
    }

    private suspend fun playVieNeuBuffer(
        buffer: StreamingAudioBuffer,
        producerJob: Job?,
        sentenceIndex: Int,
        originalText: String,
        sanitizedText: String,
        voiceId: String,
        speed: Float,
        pitch: Float,
        gen: Long
    ): Boolean = withContext(Dispatchers.IO) {
        val sampleRate = buffer.sampleRate
        val wordSpans = if (sentenceIndex >= 0) {
            VietnameseTextSegmenter.getWordSpans(originalText)
        } else {
            emptyList()
        }
        val totalWordChars = wordSpans.sumOf { it.word.length.coerceAtLeast(1) }.coerceAtLeast(1)
        val estimatedTotalSamples = ((sanitizedText.length / 13.5f) * sampleRate).toInt().coerceAtLeast(sampleRate)
        val wordSampleThresholds = IntArray(wordSpans.size)
        var cumulativeChars = 0
        for (i in wordSpans.indices) {
            wordSampleThresholds[i] = ((cumulativeChars.toFloat() / totalWordChars) * estimatedTotalSamples).toInt()
            cumulativeChars += wordSpans[i].word.length.coerceAtLeast(1)
        }
        var currentWordIdx = -1

        val chunkSamples = (sampleRate * 0.04f).toInt().coerceAtLeast(512)
        var track: AudioTrack? = null
        var trackStartHeadPos = 0
        var totalWritten = 0
        var completedNormally = false
        var triggeredPrefetch = false

        fun maybeTriggerPrefetchIfReady() {
            if (!triggeredPrefetch && buffer.isCompleted && activeUtteranceGen == gen && sentenceIndex >= 0) {
                triggeredPrefetch = true
                onReadyForPrefetchNext?.invoke(sentenceIndex, voiceId, speed)
            }
        }

        // If buffer was already 100% completed in cache, start prefetching upcoming sentences immediately!
        maybeTriggerPrefetchIfReady()

        // For short voice previews (sentenceIndex < 0), start playing immediately on the first
        // chunk (~0.65s). For full reading sentences, keep pre-buffer startup snappy (0.95s..2.2s)
        // instead of stalling several seconds before playback starts; prefetch absorbs long-term drift.
        val minPrebufferSamples = if (sentenceIndex < 0) {
            (sampleRate * 0.65f).roundToInt()
        } else {
            val liveRtf = (vieNeuEngine?.currentRtfEstimate ?: 0.85f).coerceIn(0.6f, 1.35f)
            val effectiveRatio = liveRtf * speed
            val prebufferSec = if (effectiveRatio > 0.98f) {
                // Keep below 2.2s (105,600 samples) so Packet 0+1 (12+16 frames = 107,520 samples) always satisfies prebuffer.
                (1.1f + (effectiveRatio - 0.98f) * 3.2f).coerceIn(1.1f, 2.2f)
            } else {
                0.95f
            }
            (sampleRate * prebufferSec).roundToInt()
        }
        val wasAlreadyCompleted = buffer.isCompleted
        val tPrebufStart = System.nanoTime()
        if (!buffer.awaitPrebuffer(minPrebufferSamples) { activeUtteranceGen != gen }) {
            producerJob?.cancel()
            if (producerJob != null) {
                buffer.markAborted()
            }
            return@withContext activeUtteranceGen != gen
        }
        val prebufWaitMs = (System.nanoTime() - tPrebufStart) / 1_000_000L
        Log.d(
            TAG,
            "Play VieNeu sentence $sentenceIndex: cached=$wasAlreadyCompleted, prebufWait=${prebufWaitMs}ms, readySamples=${buffer.totalSamples}, targetSamples=$minPrebufferSamples, emaRtf=${"%.2f".format(vieNeuEngine?.currentRtfEstimate ?: 0.85f)}, speed=${"%.2f".format(speed)}"
        )
        maybeTriggerPrefetchIfReady()

        val prevPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        try {
            var chunkIndex = 0
            var chunkStallCount = 0
            var totalChunkStallMs = 0L
            while (activeUtteranceGen == gen) {
                ensureActive()
                var pcmChunk = buffer.pollChunk(chunkIndex)
                if (pcmChunk == null) {
                    if (buffer.isFinished()) break
                    // Gracefully pause AudioTrack with a short fade tail instead of starving AudioFlinger
                    // into BUFFER TIMEOUT (which causes audible pops / track teardown).
                    val currentActive = track
                    var pausedForStall = false
                    val tStall0 = System.nanoTime()
                    if (currentActive != null) {
                        val softTailLen = (sampleRate * 0.008f).toInt().coerceAtLeast(128)
                        val softTail = FloatArray(softTailLen)
                        val tailW = runCatching {
                            currentActive.write(softTail, 0, softTail.size, AudioTrack.WRITE_NON_BLOCKING)
                        }.getOrDefault(0)
                        if (tailW > 0) totalWritten += tailW
                        runCatching { currentActive.pause() }
                        pausedForStall = true
                    }
                    pcmChunk = buffer.awaitChunk(chunkIndex) { activeUtteranceGen != gen } ?: break
                    val stallMs = (System.nanoTime() - tStall0) / 1_000_000L
                    if (stallMs >= 20L) {
                        chunkStallCount++
                        totalChunkStallMs += stallMs
                    }
                    if (pausedForStall && currentActive != null && activeUtteranceGen == gen) {
                        val fadeSamples = minOf((sampleRate * 0.008f).toInt(), pcmChunk.size)
                        if (fadeSamples > 0) {
                            val faded = pcmChunk.copyOf()
                            for (i in 0 until fadeSamples) {
                                faded[i] *= (i.toFloat() / fadeSamples)
                            }
                            pcmChunk = faded
                        }
                        runCatching { currentActive.play() }
                    }
                }
                chunkIndex++
                maybeTriggerPrefetchIfReady()
                if (pcmChunk.isEmpty()) continue

                val activeTrack = track ?: acquireOrBuildAudioTrack(
                    sampleRate = sampleRate,
                    speed = speed,
                    applySpeedOnTrack = true,
                    pitch = pitch
                ).let { (acquired, headPos) ->
                    if (activeUtteranceGen != gen) {
                        runCatching {
                            acquired.pause()
                            acquired.flush()
                            acquired.release()
                        }
                        return@withContext true
                    }
                    track = acquired
                    trackStartHeadPos = headPos
                    synchronized(audioTrackLock) {
                        if (activeUtteranceGen == gen) {
                            activeAudioTrack = acquired
                        }
                    }
                    _isSpeaking.value = true
                    if (activeUtteranceGen == gen) {
                        onSentenceStart?.invoke(sentenceIndex)
                    }
                    acquired
                }

                var offset = 0
                while (offset < pcmChunk.size && activeUtteranceGen == gen) {
                    ensureActive()
                    maybeTriggerPrefetchIfReady()
                    if (wordSpans.isNotEmpty()) {
                        var nextWord = currentWordIdx
                        while (nextWord + 1 < wordSpans.size &&
                            totalWritten >= wordSampleThresholds[nextWord + 1]
                        ) {
                            nextWord++
                        }
                        if (nextWord != currentWordIdx && nextWord in wordSpans.indices) {
                            currentWordIdx = nextWord
                            val span = wordSpans[currentWordIdx]
                            onWordRange?.invoke(sentenceIndex, span.start, span.end)
                        }
                    }

                    val toWrite = minOf(chunkSamples, pcmChunk.size - offset)
                    val written = activeTrack.write(pcmChunk, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                    totalWritten += written
                }
            }

            maybeTriggerPrefetchIfReady()
            if (chunkStallCount > 0) {
                Log.w(
                    TAG,
                    "VieNeu sentence $sentenceIndex mid-sentence stalls: count=$chunkStallCount, totalMs=${totalChunkStallMs}ms"
                )
            }
            val currentTrack = track
            val streamWasAbortedEarly = buffer.isAborted && !buffer.isCompleted
            val canReuseTrack = !streamWasAbortedEarly && sentenceIndex >= 0
            if (currentTrack != null && totalWritten > 0 && activeUtteranceGen == gen) {
                finishAndFlushAudioTrack(
                    track = currentTrack,
                    totalWrittenSamples = totalWritten,
                    sampleRate = sampleRate,
                    chunkSamples = chunkSamples,
                    speed = speed,
                    applySpeedOnTrack = true,
                    gen = gen,
                    startHeadPosition = trackStartHeadPos,
                    willReuseTrack = canReuseTrack
                )
                completedNormally = !streamWasAbortedEarly
            } else if (currentTrack == null && activeUtteranceGen == gen) {
                completedNormally = !streamWasAbortedEarly
            }
        } finally {
            producerJob?.cancel()
            if (producerJob != null) {
                buffer.markAborted()
            }
            if (activeUtteranceGen == gen) {
                activePlayingVieNeuKey = null
                _isSpeaking.value = false
            }
            track?.let { t ->
                synchronized(audioTrackLock) {
                    if (activeAudioTrack === t) {
                        activeAudioTrack = null
                    }
                }
                val parked = completedNormally &&
                    activeUtteranceGen == gen &&
                    sentenceIndex >= 0 &&
                    parkReusableTrack(
                        track = t,
                        sampleRate = sampleRate,
                        speed = speed,
                        applySpeedOnTrack = true,
                        pitch = pitch
                    )
                if (!parked) {
                    runCatching {
                        if (activeUtteranceGen == gen) {
                            t.stop()
                        } else {
                            t.pause()
                            t.flush()
                        }
                        t.release()
                    }
                }
            }
            if (prevPriority != null) {
                runCatching { Process.setThreadPriority(prevPriority) }
            }
        }

        if (completedNormally && activeUtteranceGen == gen) {
            onSentenceDone?.invoke(sentenceIndex)
            true
        } else {
            activeUtteranceGen != gen
        }
    }

    private suspend fun playPcmSamples(
        sentenceIndex: Int,
        originalText: String,
        audio: SynthesizedAudio,
        speed: Float = 1.0f,
        applySpeedOnTrack: Boolean = false,
        pitch: Float,
        gen: Long
    ) = withContext(Dispatchers.IO) {
        releaseReusableTrack()
        val samples = audio.samples
        val sampleRate = audio.sampleRate
        val totalSamples = samples.size
        if (totalSamples == 0) {
            if (activeUtteranceGen == gen) {
                onSentenceDone?.invoke(sentenceIndex)
            }
            return@withContext
        }

        val track = buildConfiguredAudioTrack(
            sampleRate = sampleRate,
            speed = speed,
            applySpeedOnTrack = applySpeedOnTrack,
            pitch = pitch
        )

        val stillCurrent = synchronized(audioTrackLock) {
            if (activeUtteranceGen == gen) {
                activeAudioTrack = track
                true
            } else {
                false
            }
        }
        if (!stillCurrent) {
            runCatching { track.release() }
            return@withContext
        }

        val prevPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        try {
            track.play()
            _isSpeaking.value = true
            if (activeUtteranceGen == gen) {
                onSentenceStart?.invoke(sentenceIndex)
            }

            // Prepare proportional word spans for smooth word-level highlighting
            val wordSpans = if (sentenceIndex >= 0) {
                VietnameseTextSegmenter.getWordSpans(originalText)
            } else {
                emptyList()
            }
            val totalWordChars = wordSpans.sumOf { it.word.length.coerceAtLeast(1) }.coerceAtLeast(1)
            val wordSampleThresholds = IntArray(wordSpans.size)
            var cumulativeChars = 0
            for (i in wordSpans.indices) {
                wordSampleThresholds[i] = ((cumulativeChars.toFloat() / totalWordChars) * totalSamples).toInt()
                cumulativeChars += wordSpans[i].word.length.coerceAtLeast(1)
            }
            var currentWordIdx = -1

            // Write in ~40ms chunks so stop/pause interrupts within 40ms
            val chunkSamples = (sampleRate * 0.04f).toInt().coerceAtLeast(512)
            var offset = 0

            while (offset < totalSamples && activeUtteranceGen == gen) {
                ensureActive()

                if (wordSpans.isNotEmpty()) {
                    var nextWord = currentWordIdx
                    while (nextWord + 1 < wordSpans.size && offset >= wordSampleThresholds[nextWord + 1]) {
                        nextWord++
                    }
                    if (nextWord != currentWordIdx && nextWord in wordSpans.indices) {
                        currentWordIdx = nextWord
                        val span = wordSpans[currentWordIdx]
                        onWordRange?.invoke(sentenceIndex, span.start, span.end)
                    }
                }

                val toWrite = minOf(chunkSamples, totalSamples - offset)
                val written = track.write(samples, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }

            if (offset >= totalSamples && activeUtteranceGen == gen) {
                finishAndFlushAudioTrack(
                    track = track,
                    totalWrittenSamples = totalSamples,
                    sampleRate = sampleRate,
                    chunkSamples = chunkSamples,
                    speed = speed,
                    applySpeedOnTrack = applySpeedOnTrack,
                    gen = gen
                )
            }
        } finally {
            if (activeUtteranceGen == gen) {
                _isSpeaking.value = false
            }
            synchronized(audioTrackLock) {
                if (activeAudioTrack === track) {
                    activeAudioTrack = null
                }
            }
            runCatching {
                if (activeUtteranceGen == gen) {
                    track.stop()
                } else {
                    track.pause()
                    track.flush()
                }
                track.release()
            }
            if (prevPriority != null) {
                runCatching { Process.setThreadPriority(prevPriority) }
            }
        }

        if (activeUtteranceGen == gen) {
            onSentenceDone?.invoke(sentenceIndex)
        }
    }

    /**
     * Stops current `AudioTrack` playback and cancels in-flight utterance jobs without unloading
     * the ONNX model from RAM (used for fast pause/resume or sentence skipping).
     */
    fun stop() {
        activeUtteranceGen = utteranceGenCounter.incrementAndGet()
        activePrefetchGen = prefetchGenCounter.incrementAndGet()
        activePlayingVieNeuKey = null
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        activePrefetchJob?.cancel()
        activePrefetchJob = null
        vieNeuAudiobookPlayer.stopPlayback(keepExplicitPreRender = true)
        stopActiveAudioOnly()
        releaseReusableTrack()
    }

    private fun stopActiveAudioOnly() {
        _isSpeaking.value = false
        val track = synchronized(audioTrackLock) {
            val current = activeAudioTrack
            activeAudioTrack = null
            current
        }
        if (track != null) {
            // Only pause & flush here so any blocked track.write() unblocks safely;
            // the owning playback coroutine's finally block performs the sole release().
            runCatching {
                track.pause()
                track.flush()
            }
        }
    }

    fun clearPrefetchCache() {
        activePrefetchGen = prefetchGenCounter.incrementAndGet()
        activePrefetchKey = null
        queuedPrefetchTargets = emptyList()
        activePrefetchJob?.cancel()
        activePrefetchJob = null
        clearStreamCache()
    }

    /**
     * Releases the native `OfflineTts` ONNX model from RAM and clears prefetch buffers.
     * Call this when switching to a System TTS voice or deleting an AI voice model.
     */
    fun releaseModel() {
        vieNeuAudiobookPlayer.stopPlayback(keepExplicitPreRender = false)
        stop()
        clearStreamCache()
        controllerScope.launch(synthDispatcher) {
            synthMutex.withLock {
                releaseNativeTtsLocked()
            }
        }
    }

    /**
     * Releases only the optional KittenTTS English helper from RAM and clears prefetch buffers.
     */
    fun releaseEnglishHelper() {
        clearStreamCache()
        controllerScope.launch(synthDispatcher) {
            synthMutex.withLock {
                releaseEnglishKittenLocked()
            }
        }
    }

    private fun releasePrimaryTtsLocked() {
        val current = offlineTts
        offlineTts = null
        val prevId = loadedVoiceId
        loadedVoiceId = null
        loadedPackageKey = null
        if (current != null) {
            runCatching {
                Log.i(TAG, "Releasing Sherpa-ONNX native model '$prevId' from RAM")
                current.release()
            }.onFailure { e ->
                Log.w(TAG, "Error releasing OfflineTts", e)
            }
        }
    }

    private fun releaseEnglishKittenLocked() {
        val kitten = englishKittenTts
        englishKittenTts = null
        if (kitten != null) {
            runCatching {
                Log.i(TAG, "Releasing Sherpa-ONNX KittenTTS English helper from RAM")
                kitten.release()
            }.onFailure { e ->
                Log.w(TAG, "Error releasing KittenTTS helper", e)
            }
        }
    }

    private fun releaseVieNeuLocked() {
        releaseReusableTrack()
        val current = vieNeuEngine
        vieNeuEngine = null
        if (loadedPackageKey == VoiceCatalog.VIENEU_V3_TURBO_PACKAGE_ID) {
            loadedVoiceId = null
            loadedPackageKey = null
        }
        if (current != null) {
            runCatching {
                Log.i(TAG, "Releasing VieNeu-TTS v3 Turbo engine from RAM")
                current.close()
            }.onFailure { e ->
                Log.w(TAG, "Error releasing VieNeuV3TurboEngine", e)
            }
        }
    }

    private fun releaseNativeTtsLocked() {
        releasePrimaryTtsLocked()
        releaseVieNeuLocked()
        releaseEnglishKittenLocked()
    }

    fun shutdown() {
        vieNeuAudiobookPlayer.stopPlayback(keepExplicitPreRender = false)
        stop()
        clearStreamCache()
        controllerScope.cancel()
        runCatching {
            synthExecutor.execute {
                try {
                    releaseNativeTtsLocked()
                } catch (e: Exception) {
                    Log.w(TAG, "Error releasing native TTS during shutdown", e)
                }
            }
            synthExecutor.shutdown()
        }
    }

    private fun buildCacheKey(voiceId: String, speed: Float, sanitizedText: String): String {
        val speedKey = (speed * 20f).roundToInt()
        return "$voiceId|$speedKey|${sanitizedText.hashCode()}"
    }
}
