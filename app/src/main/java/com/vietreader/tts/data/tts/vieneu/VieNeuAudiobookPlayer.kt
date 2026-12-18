package com.vietreader.tts.data.tts.vieneu

import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.vietreader.tts.data.tts.AudioTrackFactory
import com.vietreader.tts.domain.model.ChapterAudioCacheState
import com.vietreader.tts.domain.text.TextWordSpan
import com.vietreader.tts.domain.text.VietnameseTextSegmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Continuous Audiobook-style player for VieNeu-TTS v3 Turbo.
 *
 * Separates speech synthesis (background producer writing 24 kHz mono PCM16 into
 * [VieNeuChapterAudioCache]) from audio output (a single continuous `AudioTrack` consumer),
 * gating initial playback behind an adaptive buffer window (8s–20s depending on speed),
 * syncing sentence/word highlights directly against `AudioTrack.playbackHeadPosition`, and
 * pre-warming the head (~16s) of chapter `N + 1` once chapter `N` finishes synthesizing.
 */
class VieNeuAudiobookPlayer(
    private val cache: VieNeuChapterAudioCache,
    private val controllerScope: CoroutineScope,
    private val synthesize48k: suspend (voiceId: String, sanitizedText: String, isCancelled: () -> Boolean) -> FloatArray?,
    private val textSanitizer: (String) -> String,
    private val getSentencePauseMs: () -> Long,
    private val shouldPrewarmNextChapter: () -> Boolean = { false },
    private val loadNextChapterSentences: (suspend (bookId: String, nextChapterNumber: Int) -> List<String>?)? = null,
    private val getThermalStatus: () -> Int = { 0 }
) {

    companion object {
        private const val TAG = "VieNeuAudiobookPlayer"
        private const val SAMPLE_RATE = VieNeuChapterAudioCache.CACHE_SAMPLE_RATE
        private const val CHUNK_SAMPLES = 960 // 40ms @ 24 kHz
        private const val NON_SPEAKABLE_GAP_SAMPLES = 7_200 // 300ms @ 24 kHz
        private const val END_DRAIN_SILENCE_SAMPLES = 2_880 // 120ms @ 24 kHz
        private const val HEAD_POLL_INTERVAL_MS = 30L
        private const val BASE_BUFFER_SEC = 10.0f
        private const val MAX_BUFFER_SEC = 22.0f
        private const val SLIDING_HIGH_WATERMARK_SEC = 35.0f
        private const val SLIDING_LOW_WATERMARK_SEC = 22.0f
        private const val NEXT_CHAPTER_PREWARM_MIN_SEC = 16.0f
        private const val NEXT_CHAPTER_PREWARM_MAX_SENTENCES = 6
        private const val TRACK_LOW_WATER_FRAMES = (SAMPLE_RATE * 0.25f).toLong()
        private const val FADE_IN_SAMPLES = (SAMPLE_RATE * 0.008f).toInt()
    }

    private data class ProducerKey(
        val bookId: String,
        val chapterNumber: Int,
        val voiceId: String,
        val sentenceCount: Int
    )

    private data class ProducerState(
        val gen: Long,
        val key: ProducerKey,
        val sanitizedTexts: List<String>,
        val speakableMask: BooleanArray,
        val speakableEntries: List<Pair<Int, String>>,
        @Volatile var explicitPreRender: Boolean,
        @Volatile var startIndex: Int,
        @Volatile var isRunning: Boolean = true,
        val failedIndices: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap()),
        val cachedDurationsSec: FloatArray = FloatArray(sanitizedTexts.size)
    ) {
        private val durationLock = Any()

        fun seedDurations(snapshot: FloatArray) {
            synchronized(durationLock) {
                val limit = min(cachedDurationsSec.size, snapshot.size)
                snapshot.copyInto(cachedDurationsSec, destinationOffset = 0, startIndex = 0, endIndex = limit)
            }
        }

        fun getCachedDuration(index: Int): Float {
            if (index !in cachedDurationsSec.indices) return 0f
            return synchronized(durationLock) { cachedDurationsSec[index] }
        }

        fun setCachedDuration(index: Int, durationSec: Float) {
            if (index !in cachedDurationsSec.indices) return
            synchronized(durationLock) {
                cachedDurationsSec[index] = durationSec
            }
        }

        fun sumCachedDurationAhead(fromIndex: Int, upToIndexExclusive: Int): Float {
            val start = fromIndex.coerceIn(0, sanitizedTexts.size)
            val end = upToIndexExclusive.coerceIn(start, sanitizedTexts.size)
            var total = 0f
            synchronized(durationLock) {
                for (i in start until end) {
                    if (!speakableMask[i]) continue
                    val dur = cachedDurationsSec[i]
                    if (dur > 0f) {
                        total += dur
                    }
                }
            }
            return total
        }
    }

    private data class TimelineEntry(
        val sentenceIndex: Int,
        val startFrame: Long,
        val speechEndFrame: Long,
        val endFrameWithPause: Long,
        val wordSpans: List<TextWordSpan>,
        val wordStartFrames: LongArray
    )

    private val _cacheState = MutableStateFlow(ChapterAudioCacheState())
    val cacheState: StateFlow<ChapterAudioCacheState> = _cacheState.asStateFlow()

    private val _isPlayingAudio = MutableStateFlow(false)
    val isPlayingAudio: StateFlow<Boolean> = _isPlayingAudio.asStateFlow()

    var onSentenceActive: ((Int) -> Unit)? = null
    var onWordRange: ((sentenceIndex: Int, start: Int, end: Int) -> Unit)? = null
    var onChapterCompleted: (() -> Unit)? = null
    var onError: ((sentenceIndex: Int, message: String) -> Unit)? = null

    private val playbackGenCounter = AtomicLong(0L)
    private val producerGenCounter = AtomicLong(0L)
    private val cacheVersionFlow = MutableStateFlow(0L)
    private val producerWakeFlow = MutableStateFlow(0L)

    @Volatile
    private var activePlaybackSentenceIndex: Int = 0

    private val trackLock = Any()
    private val timelineLock = Any()

    @Volatile
    private var activeTrack: AudioTrack? = null
    @Volatile
    private var currentSpeed: Float = 1.0f
    @Volatile
    private var currentPitch: Float = 1.0f
    @Volatile
    private var playbackJob: Job? = null
    @Volatile
    private var producerJob: Job? = null
    @Volatile
    private var currentProducer: ProducerState? = null

    fun refreshChapterCacheState(
        isVieNeuActive: Boolean,
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>
    ) {
        if (!isVieNeuActive || bookId.isBlank() || voiceId.isBlank()) {
            val activeProducer = currentProducer
            val keepPreRender = activeProducer?.explicitPreRender == true && activeProducer.isRunning
            if (!keepPreRender) {
                _cacheState.value = ChapterAudioCacheState(isVieNeuActive = false)
            }
            return
        }

        val sanitized = rawSentences.map { textSanitizer(it).trim() }
        val speakableEntries = buildSpeakableEntries(sanitized)
        val cachedCount = cache.countCachedSentences(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            speakableEntries = speakableEntries
        )
        val prod = currentProducer
        val sameProducer = prod != null &&
            prod.isRunning &&
            prod.key.bookId == bookId &&
            prod.key.chapterNumber == chapterNumber &&
            prod.key.voiceId == voiceId &&
            prod.key.sentenceCount == rawSentences.size

        val cachedChapters = cache.listCachedChapterNumbers(bookId, voiceId)
        _cacheState.update { cur ->
            cur.copy(
                isVieNeuActive = true,
                bookId = bookId,
                chapterNumber = chapterNumber,
                voiceId = voiceId,
                cachedSentences = cachedCount,
                totalSentences = speakableEntries.size,
                isPreRendering = sameProducer && prod?.explicitPreRender == true,
                isBuffering = if (playbackJob?.isActive == true) cur.isBuffering else false,
                cachedChapterNumbers = cachedChapters,
                batchPreRenderTargetCount = if (sameProducer && prod?.explicitPreRender == true) cur.batchPreRenderTargetCount else 1,
                batchPreRenderCompletedCount = if (sameProducer && prod?.explicitPreRender == true) cur.batchPreRenderCompletedCount else 0
            )
        }
    }

    fun startPlayback(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>,
        startSentenceIndex: Int,
        speed: Float,
        pitch: Float
    ) {
        if (rawSentences.isEmpty()) {
            onChapterCompleted?.invoke()
            return
        }
        val clampedStart = startSentenceIndex.coerceIn(0, rawSentences.lastIndex)
        activePlaybackSentenceIndex = clampedStart
        producerWakeFlow.update { it + 1L }
        currentSpeed = speed.coerceIn(0.5f, 2.5f)
        currentPitch = pitch.coerceIn(0.6f, 1.6f)

        val pbGen = playbackGenCounter.incrementAndGet()
        playbackJob?.cancel()
        pauseAndFlushActiveTrack()
        _isPlayingAudio.value = false

        val sanitizedTexts = rawSentences.map { textSanitizer(it).trim() }
        val speakableEntries = buildSpeakableEntries(sanitizedTexts)
        val existing = currentProducer
        val reuseExplicit = existing != null &&
            existing.isRunning &&
            existing.explicitPreRender &&
            existing.key.bookId == bookId &&
            existing.key.chapterNumber == chapterNumber &&
            existing.key.voiceId == voiceId &&
            existing.key.sentenceCount == rawSentences.size

        val producerState = ensureProducerRunning(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            sanitizedTexts = sanitizedTexts,
            speakableEntries = speakableEntries,
            startIndex = clampedStart,
            explicitPreRender = reuseExplicit
        )

        cache.touchChapter(bookId, chapterNumber, voiceId)

        playbackJob = controllerScope.launch(Dispatchers.IO) {
            runContinuousPlayback(
                pbGen = pbGen,
                bookId = bookId,
                chapterNumber = chapterNumber,
                voiceId = voiceId,
                rawSentences = rawSentences,
                sanitizedTexts = sanitizedTexts,
                speakableMask = producerState.speakableMask,
                startSentenceIndex = clampedStart,
                producerState = producerState
            )
        }
    }

    fun startChapterPreRender(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>,
        priorityStartIndex: Int = 0
    ) {
        if (bookId.isBlank() || voiceId.isBlank() || rawSentences.isEmpty()) return
        val sanitizedTexts = rawSentences.map { textSanitizer(it).trim() }
        val speakableEntries = buildSpeakableEntries(sanitizedTexts)
        ensureProducerRunning(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            sanitizedTexts = sanitizedTexts,
            speakableEntries = speakableEntries,
            startIndex = priorityStartIndex.coerceIn(0, rawSentences.lastIndex),
            explicitPreRender = true
        )
    }

    fun startBatchPreRender(
        bookId: String,
        startChapterNumber: Int,
        chapterCount: Int,
        voiceId: String,
        firstChapterRawSentences: List<String>,
        priorityStartIndex: Int = 0
    ) {
        val count = chapterCount.coerceIn(1, 5)
        if (count <= 1) {
            startChapterPreRender(
                bookId = bookId,
                chapterNumber = startChapterNumber,
                voiceId = voiceId,
                rawSentences = firstChapterRawSentences,
                priorityStartIndex = priorityStartIndex
            )
            return
        }
        if (bookId.isBlank() || voiceId.isBlank() || firstChapterRawSentences.isEmpty()) return

        val gen = producerGenCounter.incrementAndGet()
        producerJob?.cancel()
        currentProducer?.isRunning = false

        val firstSanitized = firstChapterRawSentences.map { textSanitizer(it).trim() }
        val firstEntries = buildSpeakableEntries(firstSanitized)
        val firstMask = BooleanArray(firstSanitized.size) { isSpeakable(firstSanitized[it]) }
        val clampedStart = priorityStartIndex.coerceIn(0, firstChapterRawSentences.lastIndex)

        val state = ProducerState(
            gen = gen,
            key = ProducerKey(bookId, startChapterNumber, voiceId, firstSanitized.size),
            sanitizedTexts = firstSanitized,
            speakableMask = firstMask,
            speakableEntries = firstEntries,
            explicitPreRender = true,
            startIndex = clampedStart,
            isRunning = true
        )
        state.seedDurations(
            cache.snapshotChapterDurationsSec(
                bookId = bookId,
                chapterNumber = startChapterNumber,
                voiceId = voiceId,
                sanitizedTexts = firstSanitized,
                speakableMask = firstMask
            )
        )
        currentProducer = state

        val initialCachedFirst = cache.countCachedSentences(bookId, startChapterNumber, voiceId, firstEntries)
        _cacheState.value = ChapterAudioCacheState(
            isVieNeuActive = true,
            bookId = bookId,
            chapterNumber = startChapterNumber,
            voiceId = voiceId,
            cachedSentences = initialCachedFirst,
            totalSentences = firstEntries.size,
            isPreRendering = true,
            isBuffering = _cacheState.value.isBuffering,
            cachedChapterNumbers = cache.listCachedChapterNumbers(bookId, voiceId),
            batchPreRenderTargetCount = count,
            batchPreRenderCompletedCount = 0
        )

        producerJob = controllerScope.launch(Dispatchers.IO) {
            try {
                for (offset in 0 until count) {
                    ensureActive()
                    if (producerGenCounter.get() != gen || !state.explicitPreRender) break

                    val chapNum = startChapterNumber + offset
                    val rawTexts = if (offset == 0) {
                        firstChapterRawSentences
                    } else {
                        try {
                            loadNextChapterSentences?.invoke(bookId, chapNum)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed loading chapter $chapNum for batch pre-render: ${e.message}")
                            null
                        }
                    }
                    if (rawTexts.isNullOrEmpty()) break

                    val chapSanitized = if (offset == 0) firstSanitized else rawTexts.map { textSanitizer(it).trim() }
                    val chapEntries = if (offset == 0) firstEntries else buildSpeakableEntries(chapSanitized)
                    val totalSpeakable = chapEntries.size
                    var cachedCount = cache.countCachedSentences(bookId, chapNum, voiceId, chapEntries)
                    var chapSet = cache.listCachedChapterNumbers(bookId, voiceId)

                    _cacheState.update { cur ->
                        if (cur.bookId == bookId && cur.voiceId == voiceId) {
                            cur.copy(
                                cachedSentences = cachedCount,
                                totalSentences = totalSpeakable,
                                isPreRendering = true,
                                cachedChapterNumbers = chapSet,
                                batchPreRenderTargetCount = count,
                                batchPreRenderCompletedCount = offset
                            )
                        } else cur
                    }

                    val indicesOrder = if (offset == 0 && clampedStart > 0) {
                        (clampedStart until chapSanitized.size) + (0 until clampedStart)
                    } else {
                        chapSanitized.indices
                    }

                    for (idx in indicesOrder) {
                        ensureActive()
                        if (producerGenCounter.get() != gen || !state.explicitPreRender) break
                        val sanitized = chapSanitized[idx]
                        if (!isSpeakable(sanitized)) continue
                        if (cache.hasSentence(bookId, chapNum, voiceId, idx, sanitized)) continue

                        val pcm48 = try {
                            synthesize48k(voiceId, sanitized) {
                                producerGenCounter.get() != gen
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            Log.w(TAG, "VieNeu batch synthesis error ch$chapNum s$idx: ${e.message}")
                            null
                        }
                        if (producerGenCounter.get() != gen) return@launch

                        if (pcm48 != null && pcm48.isNotEmpty()) {
                            val wrote = cache.writeSentenceFrom48kFloat(
                                bookId = bookId,
                                chapterNumber = chapNum,
                                voiceId = voiceId,
                                sentenceIndex = idx,
                                sanitizedText = sanitized,
                                pcm48k = pcm48
                            )
                            if (wrote) {
                                if (offset == 0) {
                                    val durSec = ((pcm48.size + 1) / 2).toFloat() / SAMPLE_RATE.toFloat()
                                    state.setCachedDuration(idx, durSec)
                                }
                                cachedCount = min(cachedCount + 1, totalSpeakable)
                                if (chapNum !in chapSet) {
                                    chapSet = chapSet + chapNum
                                }
                            }
                        } else if (offset == 0) {
                            state.failedIndices.add(idx)
                        }

                        _cacheState.update { cur ->
                            if (cur.bookId == bookId && cur.voiceId == voiceId) {
                                cur.copy(
                                    cachedSentences = cachedCount,
                                    totalSentences = totalSpeakable,
                                    isPreRendering = state.explicitPreRender,
                                    cachedChapterNumbers = chapSet,
                                    batchPreRenderTargetCount = count,
                                    batchPreRenderCompletedCount = offset
                                )
                            } else cur
                        }
                        cacheVersionFlow.update { it + 1L }
                        applyThermalCooldown(isExplicitPreRender = true, bufferedAheadSec = 0f)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                state.isRunning = false
                cacheVersionFlow.update { it + 1L }
                if (producerGenCounter.get() == gen) {
                    val firstCachedFinal = cache.countCachedSentences(bookId, startChapterNumber, voiceId, firstEntries)
                    val finalSet = cache.listCachedChapterNumbers(bookId, voiceId)
                    _cacheState.update { cur ->
                        if (cur.bookId == bookId && cur.voiceId == voiceId) {
                            cur.copy(
                                chapterNumber = startChapterNumber,
                                cachedSentences = firstCachedFinal,
                                totalSentences = firstEntries.size,
                                isPreRendering = false,
                                cachedChapterNumbers = finalSet,
                                batchPreRenderTargetCount = 1,
                                batchPreRenderCompletedCount = 0
                            )
                        } else cur
                    }
                }
            }
        }
    }

    fun cancelChapterPreRender() {
        val prod = currentProducer
        if (prod != null) {
            prod.explicitPreRender = false
            if (playbackJob?.isActive != true) {
                producerGenCounter.incrementAndGet()
                prod.isRunning = false
                producerJob?.cancel()
                producerJob = null
                currentProducer = null
            }
        }
        _cacheState.update {
            it.copy(
                isPreRendering = false,
                batchPreRenderTargetCount = 1,
                batchPreRenderCompletedCount = 0
            )
        }
    }

    fun updateSpeedAndPitch(speed: Float, pitch: Float) {
        val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
        val clampedPitch = pitch.coerceIn(0.6f, 1.6f)
        currentSpeed = clampedSpeed
        currentPitch = clampedPitch
        synchronized(trackLock) {
            val track = activeTrack ?: return
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                AudioTrackFactory.applySpeedAndPitch(
                    track = track,
                    speed = clampedSpeed,
                    pitch = clampedPitch,
                    tag = TAG
                )
            }
        }
    }

    fun stopPlayback(keepExplicitPreRender: Boolean = true) {
        playbackGenCounter.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = null
        pauseAndFlushActiveTrack()
        _isPlayingAudio.value = false
        _cacheState.update { it.copy(isBuffering = false) }

        val prod = currentProducer
        val shouldKeepProducer = keepExplicitPreRender && prod?.explicitPreRender == true && prod.isRunning
        if (!shouldKeepProducer) {
            producerGenCounter.incrementAndGet()
            prod?.isRunning = false
            producerJob?.cancel()
            producerJob = null
            currentProducer = null
            _cacheState.update { it.copy(isPreRendering = false) }
        }
    }

    private fun pauseAndFlushActiveTrack() {
        synchronized(trackLock) {
            val track = activeTrack ?: return
            runCatching {
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                }
            }
        }
    }

    private fun ensureProducerRunning(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        sanitizedTexts: List<String>,
        speakableEntries: List<Pair<Int, String>>,
        startIndex: Int,
        explicitPreRender: Boolean
    ): ProducerState {
        val key = ProducerKey(
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            sentenceCount = sanitizedTexts.size
        )
        val existing = currentProducer
        if (existing != null && existing.isRunning && existing.key == key && producerJob?.isActive == true) {
            if (explicitPreRender && !existing.explicitPreRender) {
                existing.explicitPreRender = true
                producerWakeFlow.update { it + 1L }
                _cacheState.update { it.copy(isPreRendering = true) }
            }
            return existing
        }

        val gen = producerGenCounter.incrementAndGet()
        producerJob?.cancel()
        existing?.isRunning = false
        producerWakeFlow.update { it + 1L }

        val speakableMask = BooleanArray(sanitizedTexts.size) { idx ->
            isSpeakable(sanitizedTexts[idx])
        }
        val state = ProducerState(
            gen = gen,
            key = key,
            sanitizedTexts = sanitizedTexts,
            speakableMask = speakableMask,
            speakableEntries = speakableEntries,
            explicitPreRender = explicitPreRender,
            startIndex = startIndex,
            isRunning = true
        )
        state.seedDurations(
            cache.snapshotChapterDurationsSec(
                bookId = bookId,
                chapterNumber = chapterNumber,
                voiceId = voiceId,
                sanitizedTexts = sanitizedTexts,
                speakableMask = speakableMask
            )
        )
        currentProducer = state

        val initialCached = cache.countCachedSentences(bookId, chapterNumber, voiceId, speakableEntries)
        val totalSpeakable = speakableEntries.size
        var currentCachedChapters = cache.listCachedChapterNumbers(bookId, voiceId)
        _cacheState.value = ChapterAudioCacheState(
            isVieNeuActive = true,
            bookId = bookId,
            chapterNumber = chapterNumber,
            voiceId = voiceId,
            cachedSentences = initialCached,
            totalSentences = totalSpeakable,
            isPreRendering = explicitPreRender && initialCached < totalSpeakable,
            isBuffering = _cacheState.value.isBuffering,
            cachedChapterNumbers = currentCachedChapters
        )

        val chapterAlreadyCached = initialCached >= totalSpeakable
        val canPrewarmNext = shouldPrewarmNextChapter() && loadNextChapterSentences != null
        if (chapterAlreadyCached && !canPrewarmNext) {
            state.isRunning = false
            return state
        }

        producerJob = controllerScope.launch(Dispatchers.IO) {
            var cachedCount = initialCached
            try {
                if (!chapterAlreadyCached) {
                    suspend fun synthesizeSentenceAt(idx: Int) {
                        if (producerGenCounter.get() != gen || !state.speakableMask[idx]) return
                        val sanitized = state.sanitizedTexts[idx]
                        if (state.getCachedDuration(idx) > 0f &&
                            cache.hasSentence(bookId, chapterNumber, voiceId, idx, sanitized)
                        ) return

                        // Sliding Buffer Window: during normal playback, pause synthesis at 0% CPU once
                        // >= 35s is buffered ahead of listener, resuming when buffer drops below 22s.
                        if (!state.explicitPreRender) {
                            while (producerGenCounter.get() == gen && !state.explicitPreRender) {
                                val aheadSec = computeBufferedAheadSec(
                                    state = state,
                                    fromIndex = activePlaybackSentenceIndex.coerceAtLeast(state.startIndex),
                                    upToIndexExclusive = idx
                                )
                                if (aheadSec < SLIDING_HIGH_WATERMARK_SEC) break
                                val wakeVer = producerWakeFlow.value
                                producerWakeFlow.first {
                                    it != wakeVer ||
                                        producerGenCounter.get() != gen ||
                                        state.explicitPreRender ||
                                        computeBufferedAheadSec(
                                            state = state,
                                            fromIndex = activePlaybackSentenceIndex.coerceAtLeast(state.startIndex),
                                            upToIndexExclusive = idx
                                        ) < SLIDING_LOW_WATERMARK_SEC
                                }
                            }
                        }
                        if (producerGenCounter.get() != gen) return

                        val pcm48 = try {
                            synthesize48k(voiceId, sanitized) {
                                producerGenCounter.get() != gen
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            Log.w(TAG, "VieNeu background synthesis error at sentence $idx: ${e.message}")
                            null
                        }
                        if (producerGenCounter.get() != gen) return

                        if (pcm48 != null && pcm48.isNotEmpty()) {
                            val wrote = cache.writeSentenceFrom48kFloat(
                                bookId = bookId,
                                chapterNumber = chapterNumber,
                                voiceId = voiceId,
                                sentenceIndex = idx,
                                sanitizedText = sanitized,
                                pcm48k = pcm48
                            )
                            if (wrote) {
                                val durSec = ((pcm48.size + 1) / 2).toFloat() / SAMPLE_RATE.toFloat()
                                state.setCachedDuration(idx, durSec)
                                cachedCount = min(cachedCount + 1, totalSpeakable)
                                if (chapterNumber !in currentCachedChapters) {
                                    currentCachedChapters = currentCachedChapters + chapterNumber
                                }
                            }
                        } else {
                            state.failedIndices.add(idx)
                        }

                        updateCacheProgressIfMatching(
                            bookId = bookId,
                            chapterNumber = chapterNumber,
                            voiceId = voiceId,
                            cachedCount = cachedCount,
                            totalSpeakable = totalSpeakable,
                            isPreRendering = state.explicitPreRender && cachedCount < totalSpeakable,
                            cachedChapters = currentCachedChapters
                        )
                        cacheVersionFlow.update { it + 1L }

                        val aheadAfterSec = if (state.explicitPreRender) {
                            0f
                        } else {
                            computeBufferedAheadSec(
                                state = state,
                                fromIndex = activePlaybackSentenceIndex.coerceAtLeast(state.startIndex),
                                upToIndexExclusive = idx + 1
                            )
                        }
                        applyThermalCooldown(
                            isExplicitPreRender = state.explicitPreRender,
                            bufferedAheadSec = aheadAfterSec
                        )
                    }

                    // 1. Synthesize forward from playback startIndex..lastIndex
                    for (idx in state.startIndex until state.sanitizedTexts.size) {
                        ensureActive()
                        if (producerGenCounter.get() != gen) return@launch
                        synthesizeSentenceAt(idx)
                    }

                    // 2. If explicit chapter pre-render is enabled, backfill sentences 0 until startIndex
                    if (state.explicitPreRender && state.startIndex > 0) {
                        for (idx in 0 until state.startIndex) {
                            ensureActive()
                            if (producerGenCounter.get() != gen || !state.explicitPreRender) break
                            synthesizeSentenceAt(idx)
                        }
                    }
                }

                // Clear current-chapter PreRendering flag cleanly before silently warming N+1 head
                if (producerGenCounter.get() == gen) {
                    updateCacheProgressIfMatching(
                        bookId = bookId,
                        chapterNumber = chapterNumber,
                        voiceId = voiceId,
                        cachedCount = cachedCount,
                        totalSpeakable = totalSpeakable,
                        isPreRendering = false
                    )
                }

                // 3. Cross-chapter lookahead: warm head (~16s) of chapter N+1 then stop cleanly
                if (producerGenCounter.get() == gen &&
                    state.failedIndices.isEmpty() &&
                    shouldPrewarmNextChapter()
                ) {
                    prewarmNextChapterHead(
                        gen = gen,
                        bookId = bookId,
                        nextChapterNumber = chapterNumber + 1,
                        voiceId = voiceId
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                state.isRunning = false
                cacheVersionFlow.update { it + 1L }
                if (producerGenCounter.get() == gen) {
                    val finalCached = if (chapterAlreadyCached) {
                        totalSpeakable
                    } else {
                        cache.countCachedSentences(bookId, chapterNumber, voiceId, speakableEntries)
                    }
                    updateCacheProgressIfMatching(
                        bookId = bookId,
                        chapterNumber = chapterNumber,
                        voiceId = voiceId,
                        cachedCount = finalCached,
                        totalSpeakable = totalSpeakable,
                        isPreRendering = false,
                        cachedChapters = cache.listCachedChapterNumbers(bookId, voiceId)
                    )
                }
            }
        }
        return state
    }

    private fun updateCacheProgressIfMatching(
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        cachedCount: Int,
        totalSpeakable: Int,
        isPreRendering: Boolean,
        cachedChapters: Set<Int>? = null
    ) {
        _cacheState.update { cur ->
            if (cur.bookId == bookId &&
                cur.chapterNumber == chapterNumber &&
                cur.voiceId == voiceId
            ) {
                cur.copy(
                    cachedSentences = cachedCount,
                    totalSentences = totalSpeakable,
                    isPreRendering = isPreRendering,
                    cachedChapterNumbers = cachedChapters ?: cur.cachedChapterNumbers
                )
            } else {
                cur
            }
        }
    }

    private suspend fun prewarmNextChapterHead(
        gen: Long,
        bookId: String,
        nextChapterNumber: Int,
        voiceId: String
    ) {
        val loader = loadNextChapterSentences ?: return
        val nextRawSentences = try {
            loader(bookId, nextChapterNumber)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Failed loading chapter $nextChapterNumber for prewarm: ${e.message}")
            null
        }
        if (nextRawSentences.isNullOrEmpty() || producerGenCounter.get() != gen) return

        val requiredSec = max(targetBufferSeconds(currentSpeed), NEXT_CHAPTER_PREWARM_MIN_SEC)
        var bufferedSec = 0f
        var speakableProcessed = 0

        for (idx in nextRawSentences.indices) {
            currentCoroutineContext().ensureActive()
            if (producerGenCounter.get() != gen || !shouldPrewarmNextChapter()) return
            if (bufferedSec >= requiredSec || speakableProcessed >= NEXT_CHAPTER_PREWARM_MAX_SENTENCES) break

            val sanitized = textSanitizer(nextRawSentences[idx]).trim()
            if (!isSpeakable(sanitized)) continue

            speakableProcessed++
            if (cache.hasSentence(bookId, nextChapterNumber, voiceId, idx, sanitized)) {
                bufferedSec += cache.getSentenceDurationSeconds(
                    bookId = bookId,
                    chapterNumber = nextChapterNumber,
                    voiceId = voiceId,
                    sentenceIndex = idx,
                    sanitizedText = sanitized
                ).coerceAtLeast(0.25f)
                continue
            }

            val pcm48 = try {
                synthesize48k(voiceId, sanitized) {
                    producerGenCounter.get() != gen
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "VieNeu next-chapter prewarm error at ch$nextChapterNumber s$idx: ${e.message}")
                return
            }
            if (producerGenCounter.get() != gen) return

            if (pcm48 != null && pcm48.isNotEmpty()) {
                cache.writeSentenceFrom48kFloat(
                    bookId = bookId,
                    chapterNumber = nextChapterNumber,
                    voiceId = voiceId,
                    sentenceIndex = idx,
                    sanitizedText = sanitized,
                    pcm48k = pcm48
                )
                bufferedSec += pcm48.size.toFloat() / (SAMPLE_RATE * 2.0f)
                applyThermalCooldown(isExplicitPreRender = true, bufferedAheadSec = 0f)
            } else {
                return
            }
        }

        if (bufferedSec > 0f && producerGenCounter.get() == gen) {
            Log.d(
                TAG,
                "Pre-warmed chapter $nextChapterNumber head: ${"%.1f".format(bufferedSec)}s ($speakableProcessed sentences)"
            )
        }
    }

    private suspend fun awaitBufferReady(
        pbGen: Long,
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        fromSentenceIndex: Int,
        sanitizedTexts: List<String>,
        speakableMask: BooleanArray,
        producerState: ProducerState,
        requiredSec: Float
    ): Boolean {
        while (playbackGenCounter.get() == pbGen) {
            currentCoroutineContext().ensureActive()

            var contiguousSec = 0f
            var hitUncached = false
            var hitFailed = false
            for (idx in fromSentenceIndex until sanitizedTexts.size) {
                if (!speakableMask[idx]) continue
                var durSec = producerState.getCachedDuration(idx)
                if (durSec <= 0f) {
                    val sanitized = sanitizedTexts[idx]
                    val diskDur = cache.getSentenceDurationSeconds(
                        bookId = bookId,
                        chapterNumber = chapterNumber,
                        voiceId = voiceId,
                        sentenceIndex = idx,
                        sanitizedText = sanitized
                    )
                    if (diskDur > 0f) {
                        producerState.setCachedDuration(idx, diskDur)
                        durSec = diskDur
                    }
                }
                if (durSec > 0f) {
                    contiguousSec += durSec.coerceAtLeast(0.25f)
                    if (contiguousSec >= requiredSec) {
                        return true
                    }
                } else {
                    if (idx in producerState.failedIndices || !producerState.isRunning) {
                        hitFailed = true
                    }
                    hitUncached = true
                    break
                }
            }

            if (!hitUncached) return true
            if (hitFailed) return false

            val observedVer = cacheVersionFlow.value
            cacheVersionFlow.first {
                it != observedVer ||
                    playbackGenCounter.get() != pbGen ||
                    !producerState.isRunning
            }
        }
        return false
    }

    private fun targetBufferSeconds(speed: Float): Float {
        return if (speed <= 1.0f) {
            BASE_BUFFER_SEC
        } else {
            (BASE_BUFFER_SEC + (speed - 1.0f) * 24.0f).coerceIn(BASE_BUFFER_SEC, MAX_BUFFER_SEC)
        }
    }

    private fun buildAudioTrack(speed: Float, pitch: Float): AudioTrack {
        val minBufBytes = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)
        val bufferBytes = max(minBufBytes * 4, SAMPLE_RATE * 2 * 2) // >= 2s of 16-bit PCM

        val track = AudioTrackFactory.createSpeechTrack(
            sampleRate = SAMPLE_RATE,
            encoding = AudioFormat.ENCODING_PCM_16BIT,
            bufferSizeBytes = bufferBytes,
            tag = TAG
        )

        if (kotlin.math.abs(speed - 1.0f) > 0.03f || kotlin.math.abs(pitch - 1.0f) > 0.03f) {
            AudioTrackFactory.applySpeedAndPitch(
                track = track,
                speed = speed,
                pitch = pitch,
                tag = TAG
            )
        }
        return track
    }

    private suspend fun runContinuousPlayback(
        pbGen: Long,
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        rawSentences: List<String>,
        sanitizedTexts: List<String>,
        speakableMask: BooleanArray,
        startSentenceIndex: Int,
        producerState: ProducerState
    ) {
        val prevPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }

        val timeline = ArrayDeque<TimelineEntry>()
        var track: AudioTrack? = null
        var trackerJob: Job? = null
        var totalFramesWritten = 0L
        var completedNormally = false

        try {
            // 1. Initial Audiobook Buffer Gate (8s..20s depending on speed)
            _cacheState.update { it.copy(isBuffering = true) }
            val ready = awaitBufferReady(
                pbGen = pbGen,
                bookId = bookId,
                chapterNumber = chapterNumber,
                voiceId = voiceId,
                fromSentenceIndex = startSentenceIndex,
                sanitizedTexts = sanitizedTexts,
                speakableMask = speakableMask,
                producerState = producerState,
                requiredSec = targetBufferSeconds(currentSpeed)
            )
            if (playbackGenCounter.get() != pbGen) return
            _cacheState.update { it.copy(isBuffering = false) }
            if (!ready &&
                speakableMask[startSentenceIndex] &&
                !cache.hasSentence(bookId, chapterNumber, voiceId, startSentenceIndex, sanitizedTexts[startSentenceIndex])
            ) {
                Log.w(TAG, "VieNeu initial buffer unable to synthesize sentence $startSentenceIndex")
                onError?.invoke(startSentenceIndex, "Không thể tạo giọng đọc VieNeu cho chương này")
                return
            }

            val createdTrack = buildAudioTrack(currentSpeed, currentPitch)
            synchronized(trackLock) {
                if (playbackGenCounter.get() != pbGen) {
                    runCatching { createdTrack.release() }
                    return
                }
                activeTrack = createdTrack
            }
            track = createdTrack
            createdTrack.play()
            _isPlayingAudio.value = true

            // 2. Real-time AudioTrack.playbackHeadPosition tracker for exact sentence & word sync
            trackerJob = controllerScope.launch(Dispatchers.Default) {
                syncTimelineLoop(pbGen, createdTrack, timeline)
            }

            val silenceChunk = ShortArray(CHUNK_SAMPLES)
            var isTrackPausedForBuffer = false

            // 3. Stream sentences sequentially into the SINGLE AudioTrack
            for (idx in startSentenceIndex until rawSentences.size) {
                if (playbackGenCounter.get() != pbGen) return
                currentCoroutineContext().ensureActive()

                val rawText = rawSentences[idx]
                val sanitized = sanitizedTexts[idx]

                if (!speakableMask[idx]) {
                    val startFrame = totalFramesWritten
                    totalFramesWritten += writeSilenceFrames(
                        pbGen = pbGen,
                        track = createdTrack,
                        silenceChunk = silenceChunk,
                        frameCount = NON_SPEAKABLE_GAP_SAMPLES
                    )
                    synchronized(timelineLock) {
                        timeline.addLast(
                            TimelineEntry(
                                sentenceIndex = idx,
                                startFrame = startFrame,
                                speechEndFrame = totalFramesWritten,
                                endFrameWithPause = totalFramesWritten,
                                wordSpans = emptyList(),
                                wordStartFrames = LongArray(0)
                            )
                        )
                    }
                    continue
                }

                var pcm16 = cache.readSentencePcm16(bookId, chapterNumber, voiceId, idx, sanitized)
                if (pcm16 == null) {
                    val waitOutcome = awaitSentenceOrRebuffer(
                        pbGen = pbGen,
                        bookId = bookId,
                        chapterNumber = chapterNumber,
                        voiceId = voiceId,
                        idx = idx,
                        sanitized = sanitized,
                        sanitizedTexts = sanitizedTexts,
                        speakableMask = speakableMask,
                        producerState = producerState,
                        track = createdTrack,
                        silenceChunk = silenceChunk,
                        isTrackPausedForBuffer = isTrackPausedForBuffer,
                        totalFramesWritten = totalFramesWritten
                    )
                    totalFramesWritten = waitOutcome.totalFramesWritten
                    isTrackPausedForBuffer = waitOutcome.isTrackPaused
                    pcm16 = waitOutcome.pcm16
                }

                if (playbackGenCounter.get() != pbGen) return
                if (pcm16 == null || pcm16.isEmpty()) {
                    Log.w(TAG, "Skipping unavailable VieNeu cached sentence $idx")
                    continue
                }

                if (isTrackPausedForBuffer) {
                    applyFadeIn(pcm16)
                    runCatching { createdTrack.play() }
                    isTrackPausedForBuffer = false
                    _cacheState.update { it.copy(isBuffering = false) }
                }

                recordSentenceTimelineEntry(
                    timeline = timeline,
                    sentenceIndex = idx,
                    rawText = rawText,
                    speechFrames = pcm16.size,
                    sentenceStartFrame = totalFramesWritten,
                    pauseFrames = computePauseFrames(idx, rawSentences.lastIndex)
                ).also { pauseFrames ->
                    // Write sentence PCM16 in 40ms chunks into the continuous AudioTrack
                    var offset = 0
                    while (offset < pcm16.size && playbackGenCounter.get() == pbGen) {
                        currentCoroutineContext().ensureActive()
                        val toWrite = min(CHUNK_SAMPLES, pcm16.size - offset)
                        val written = createdTrack.write(pcm16, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                        totalFramesWritten += written
                    }
                    if (pauseFrames > 0 && playbackGenCounter.get() == pbGen) {
                        totalFramesWritten += writeSilenceFrames(pbGen, createdTrack, silenceChunk, pauseFrames)
                    }
                }
            }

            if (playbackGenCounter.get() != pbGen) return

            // 4. Write brief trailing silence and wait for AudioTrack to drain completely
            totalFramesWritten += writeSilenceFrames(pbGen, createdTrack, silenceChunk, END_DRAIN_SILENCE_SAMPLES)
            drainAudioTrack(pbGen, createdTrack, totalFramesWritten)

            if (playbackGenCounter.get() == pbGen) {
                delay(45L)
                completedNormally = true
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Error in VieNeuAudiobookPlayer continuous playback", e)
            if (playbackGenCounter.get() == pbGen) {
                onError?.invoke(startSentenceIndex, e.message ?: "Lỗi phát audio VieNeu")
            }
        } finally {
            trackerJob?.cancel()
            _isPlayingAudio.value = false
            _cacheState.update { it.copy(isBuffering = false) }
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
            }
            track?.let { t ->
                runCatching {
                    if (completedNormally && playbackGenCounter.get() == pbGen) {
                        t.stop()
                    } else {
                        t.pause()
                        t.flush()
                    }
                    t.release()
                }
            }
            if (prevPriority != null) {
                runCatching { Process.setThreadPriority(prevPriority) }
            }
        }

        if (completedNormally && playbackGenCounter.get() == pbGen) {
            onChapterCompleted?.invoke()
        }
    }

    private data class BufferWaitResult(
        val pcm16: ShortArray?,
        val totalFramesWritten: Long,
        val isTrackPaused: Boolean
    )

    private suspend fun awaitSentenceOrRebuffer(
        pbGen: Long,
        bookId: String,
        chapterNumber: Int,
        voiceId: String,
        idx: Int,
        sanitized: String,
        sanitizedTexts: List<String>,
        speakableMask: BooleanArray,
        producerState: ProducerState,
        track: AudioTrack,
        silenceChunk: ShortArray,
        isTrackPausedForBuffer: Boolean,
        totalFramesWritten: Long
    ): BufferWaitResult {
        var writtenTotal = totalFramesWritten
        var paused = isTrackPausedForBuffer
        var pcm16: ShortArray? = null

        while (pcm16 == null && playbackGenCounter.get() == pbGen) {
            val head = safePlaybackHead(track, fallback = writtenTotal)
            val remainingQueued = (writtenTotal - head).coerceAtLeast(0L)
            if (!paused && remainingQueued < TRACK_LOW_WATER_FRAMES) {
                val tailWrite = min(FADE_IN_SAMPLES, CHUNK_SAMPLES)
                val w = track.write(silenceChunk, 0, tailWrite, AudioTrack.WRITE_NON_BLOCKING)
                if (w > 0) writtenTotal += w
                runCatching { track.pause() }
                paused = true
                _cacheState.update { it.copy(isBuffering = true) }

                val bufferedOk = awaitBufferReady(
                    pbGen = pbGen,
                    bookId = bookId,
                    chapterNumber = chapterNumber,
                    voiceId = voiceId,
                    fromSentenceIndex = idx,
                    sanitizedTexts = sanitizedTexts,
                    speakableMask = speakableMask,
                    producerState = producerState,
                    requiredSec = targetBufferSeconds(currentSpeed)
                )
                _cacheState.update { it.copy(isBuffering = false) }
                if (playbackGenCounter.get() != pbGen) break
                pcm16 = cache.readSentencePcm16(bookId, chapterNumber, voiceId, idx, sanitized)
                if (pcm16 == null && !bufferedOk) break
            } else {
                if (idx in producerState.failedIndices || !producerState.isRunning) {
                    pcm16 = cache.readSentencePcm16(bookId, chapterNumber, voiceId, idx, sanitized)
                    break
                }
                val ver = cacheVersionFlow.value
                cacheVersionFlow.first {
                    it != ver ||
                        playbackGenCounter.get() != pbGen ||
                        !producerState.isRunning ||
                        (writtenTotal - safePlaybackHead(track, fallback = writtenTotal)) < TRACK_LOW_WATER_FRAMES
                }
                pcm16 = cache.readSentencePcm16(bookId, chapterNumber, voiceId, idx, sanitized)
            }
        }
        return BufferWaitResult(pcm16, writtenTotal, paused)
    }

    private suspend fun syncTimelineLoop(
        pbGen: Long,
        track: AudioTrack,
        timeline: ArrayDeque<TimelineEntry>
    ) {
        var lastReportedSentence = -1
        var lastReportedWord = -1
        while (playbackGenCounter.get() == pbGen) {
            val head = safePlaybackHead(track, fallback = 0L)
            var matchedEntry: TimelineEntry? = null
            synchronized(timelineLock) {
                while (timeline.size > 1 && head >= timeline.first().endFrameWithPause) {
                    timeline.removeFirst()
                }
                for (entry in timeline) {
                    if (head >= entry.startFrame && head < entry.endFrameWithPause) {
                        matchedEntry = entry
                        break
                    }
                }
                if (matchedEntry == null && timeline.isNotEmpty() && head >= timeline.first().startFrame) {
                    matchedEntry = timeline.first()
                }
            }

            val active = matchedEntry
            if (active != null) {
                if (active.sentenceIndex != lastReportedSentence) {
                    lastReportedSentence = active.sentenceIndex
                    lastReportedWord = -1
                    activePlaybackSentenceIndex = active.sentenceIndex
                    producerWakeFlow.update { it + 1L }
                    onSentenceActive?.invoke(active.sentenceIndex)
                }
                val spans = active.wordSpans
                if (spans.isNotEmpty() && head >= active.startFrame && head <= active.speechEndFrame) {
                    val localFrame = head - active.startFrame
                    val thresholds = active.wordStartFrames
                    var nextWord = lastReportedWord.coerceAtLeast(-1)
                    while (nextWord + 1 < spans.size && localFrame >= thresholds[nextWord + 1]) {
                        nextWord++
                    }
                    if (nextWord in spans.indices && nextWord != lastReportedWord) {
                        lastReportedWord = nextWord
                        val span = spans[nextWord]
                        onWordRange?.invoke(active.sentenceIndex, span.start, span.end)
                    }
                }
            }
            delay(HEAD_POLL_INTERVAL_MS)
        }
    }

    private fun recordSentenceTimelineEntry(
        timeline: ArrayDeque<TimelineEntry>,
        sentenceIndex: Int,
        rawText: String,
        speechFrames: Int,
        sentenceStartFrame: Long,
        pauseFrames: Int
    ): Int {
        val wordSpans = VietnameseTextSegmenter.getWordSpans(rawText)
        val totalWordChars = wordSpans.sumOf { it.word.length.coerceAtLeast(1) }.coerceAtLeast(1)
        val wordStartFrames = LongArray(wordSpans.size)
        var cumChars = 0
        for (wIdx in wordSpans.indices) {
            wordStartFrames[wIdx] = ((cumChars.toDouble() / totalWordChars.toDouble()) * speechFrames).toLong()
            cumChars += wordSpans[wIdx].word.length.coerceAtLeast(1)
        }
        val speechEndFrame = sentenceStartFrame + speechFrames.toLong()
        synchronized(timelineLock) {
            timeline.addLast(
                TimelineEntry(
                    sentenceIndex = sentenceIndex,
                    startFrame = sentenceStartFrame,
                    speechEndFrame = speechEndFrame,
                    endFrameWithPause = speechEndFrame + pauseFrames.toLong(),
                    wordSpans = wordSpans,
                    wordStartFrames = wordStartFrames
                )
            )
        }
        return pauseFrames
    }

    private suspend fun writeSilenceFrames(
        pbGen: Long,
        track: AudioTrack,
        silenceChunk: ShortArray,
        frameCount: Int
    ): Long {
        var remaining = frameCount
        var totalWritten = 0L
        while (remaining > 0 && playbackGenCounter.get() == pbGen) {
            currentCoroutineContext().ensureActive()
            val toWrite = min(CHUNK_SAMPLES, remaining)
            val written = track.write(silenceChunk, 0, toWrite, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) break
            remaining -= written
            totalWritten += written
        }
        return totalWritten
    }

    private suspend fun drainAudioTrack(pbGen: Long, track: AudioTrack, finalTargetFrames: Long) {
        val speedDiv = currentSpeed.coerceIn(0.5f, 2.5f)
        val maxWaitMs = (3000f / speedDiv).toLong().coerceIn(1500L, 6000L)
        var waitedMs = 0L
        while (playbackGenCounter.get() == pbGen && waitedMs < maxWaitMs) {
            currentCoroutineContext().ensureActive()
            if (safePlaybackHead(track, fallback = finalTargetFrames) >= finalTargetFrames) break
            delay(20L)
            waitedMs += 20L
        }
    }

    private fun computeBufferedAheadSec(
        state: ProducerState,
        fromIndex: Int,
        upToIndexExclusive: Int
    ): Float {
        return state.sumCachedDurationAhead(fromIndex, upToIndexExclusive)
    }

    private suspend fun applyThermalCooldown(
        isExplicitPreRender: Boolean,
        bufferedAheadSec: Float
    ) {
        val thermal = getThermalStatus()
        val cooldownMs = if (isExplicitPreRender) {
            when {
                thermal >= 3 -> 1_200L
                thermal >= 2 -> 500L
                else -> 120L
            }
        } else {
            when {
                thermal >= 3 && bufferedAheadSec >= 8.0f -> 1_200L
                thermal >= 2 && bufferedAheadSec >= 8.0f -> 500L
                bufferedAheadSec >= 18.0f -> 300L
                else -> 0L
            }
        }
        if (cooldownMs > 0L) {
            delay(cooldownMs)
        }
    }

    private fun computePauseFrames(sentenceIndex: Int, lastIndex: Int): Int {
        if (sentenceIndex >= lastIndex) return 0
        val pauseMs = getSentencePauseMs().coerceIn(0L, 2500L)
        return ((pauseMs / 1000.0) * SAMPLE_RATE).roundToInt().coerceAtLeast(0)
    }

    private fun applyFadeIn(pcm16: ShortArray) {
        val fadeSamples = min(FADE_IN_SAMPLES, pcm16.size)
        if (fadeSamples <= 1) return
        for (i in 0 until fadeSamples) {
            val gain = i.toFloat() / fadeSamples.toFloat()
            pcm16[i] = (pcm16[i] * gain).roundToInt().toShort()
        }
    }

    private fun safePlaybackHead(track: AudioTrack, fallback: Long): Long {
        return runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(fallback)
    }

    private fun buildSpeakableEntries(sanitizedTexts: List<String>): List<Pair<Int, String>> {
        val entries = ArrayList<Pair<Int, String>>(sanitizedTexts.size)
        for (i in sanitizedTexts.indices) {
            val s = sanitizedTexts[i]
            if (isSpeakable(s)) {
                entries.add(i to s)
            }
        }
        return entries
    }

    private fun isSpeakable(sanitized: String): Boolean {
        return sanitized.isNotBlank() && sanitized.any { it.isLetterOrDigit() }
    }
}
