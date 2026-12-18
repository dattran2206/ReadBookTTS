package com.vietreader.tts.data.repository

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates the playback sleep-timer countdown and 15-second reading-time accumulation loop
 * on behalf of [BookRepositoryImpl].
 */
internal class SleepTimerCoordinator(
    private val scope: CoroutineScope,
    private val isPlayingProvider: () -> Boolean,
    private val onSleepTimerExpired: () -> Unit
) {

    companion object {
        private const val TAG = "SleepTimerCoordinator"
        private const val READING_TICK_MS = 15_000L
        private const val READING_TICK_SECONDS = 15L
    }

    private val _sleepTimerMinutes = MutableStateFlow(0)
    val sleepTimerMinutes: StateFlow<Int> = _sleepTimerMinutes.asStateFlow()

    private val _sleepTimerRemainingSeconds = MutableStateFlow(0)
    val sleepTimerRemainingSeconds: StateFlow<Int> = _sleepTimerRemainingSeconds.asStateFlow()

    private var sleepTimerJob: Job? = null
    private var readingTimeTrackerJob: Job? = null

    fun initializeDefaultMinutes(minutes: Int) {
        _sleepTimerMinutes.value = minutes
        _sleepTimerRemainingSeconds.value = minutes * 60
    }

    fun setSleepTimer(minutes: Int, isPlaying: Boolean) {
        _sleepTimerMinutes.value = minutes
        _sleepTimerRemainingSeconds.value = minutes * 60
        sleepTimerJob?.cancel()
        if (minutes > 0 && isPlaying) {
            startCountdown()
        }
    }

    fun startIfConfigured() {
        if (_sleepTimerMinutes.value > 0) {
            if (_sleepTimerRemainingSeconds.value <= 0) {
                _sleepTimerRemainingSeconds.value = _sleepTimerMinutes.value * 60
            }
            startCountdown()
        }
    }

    fun cancelCountdown() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }

    fun startReadingTimeTracker(onRecordSeconds: (Long) -> Unit) {
        readingTimeTrackerJob?.cancel()
        readingTimeTrackerJob = scope.launch {
            while (isActive && isPlayingProvider()) {
                delay(READING_TICK_MS)
                if (isPlayingProvider()) {
                    onRecordSeconds(READING_TICK_SECONDS)
                }
            }
        }
    }

    fun stopReadingTimeTracker() {
        readingTimeTrackerJob?.cancel()
        readingTimeTrackerJob = null
    }

    private fun startCountdown() {
        sleepTimerJob?.cancel()
        sleepTimerJob = scope.launch {
            while (isActive && _sleepTimerRemainingSeconds.value > 0) {
                delay(1000L)
                if (isPlayingProvider()) {
                    val rem = _sleepTimerRemainingSeconds.value - 1
                    _sleepTimerRemainingSeconds.value = rem
                    if (rem <= 0) {
                        Log.i(TAG, "Sleep timer expired: pausing playback and releasing native AI model")
                        stopReadingTimeTracker()
                        _sleepTimerMinutes.value = 0
                        onSleepTimerExpired()
                        break
                    }
                }
            }
        }
    }
}
