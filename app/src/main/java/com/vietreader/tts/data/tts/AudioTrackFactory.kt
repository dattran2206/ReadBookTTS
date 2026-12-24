package com.vietreader.tts.data.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.util.Log

/**
 * Shared factory for configuring low-latency mono speech [AudioTrack] instances and safely
 * updating speed/pitch [PlaybackParams] across TTS playback engines.
 */
object AudioTrackFactory {

    fun createSpeechTrack(
        sampleRate: Int,
        encoding: Int,
        bufferSizeBytes: Int,
        startThresholdSeconds: Float = 0.08f,
        tag: String = "AudioTrackFactory"
    ): AudioTrack {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSizeBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && startThresholdSeconds > 0f) {
            runCatching {
                val threshold = (sampleRate * startThresholdSeconds).toInt()
                    .coerceIn(512, track.bufferSizeInFrames)
                track.startThresholdInFrames = threshold
            }.onFailure { err ->
                Log.w(tag, "Failed setting AudioTrack startThresholdInFrames: ${err.message}", err)
            }
        }
        return track
    }

    fun applySpeedAndPitch(
        track: AudioTrack,
        speed: Float,
        pitch: Float,
        tag: String = "AudioTrackFactory"
    ): Boolean {
        return runCatching {
            track.playbackParams = PlaybackParams()
                .setPitch(pitch)
                .setSpeed(speed)
            true
        }.onFailure { err ->
            Log.w(tag, "Failed setting AudioTrack PlaybackParams(speed=$speed, pitch=$pitch): ${err.message}", err)
        }.getOrDefault(false)
    }
}
