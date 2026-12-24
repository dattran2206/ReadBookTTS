package com.vietreader.tts.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackProgressStoreTest {

    @Test
    fun encodeAndDecode_roundTripsValidSnapshot() {
        val snapshot = BookProgressSnapshot(
            currentChapterNumber = 1019,
            currentSentenceIndex = 42,
            currentChapterProgressPercent = 67,
            progressPercent = 49,
            currentPositionSeconds = 185,
            lastReadEpochMillis = 1_797_260_179_082L
        )

        val encoded = PlaybackProgressStore.encode(snapshot)
        val decoded = PlaybackProgressStore.decode(encoded)

        assertEquals(snapshot, decoded)
    }

    @Test
    fun encode_clampsOutOfRangeValuesSafely() {
        val snapshot = BookProgressSnapshot(
            currentChapterNumber = -3,
            currentSentenceIndex = -10,
            currentChapterProgressPercent = 150,
            progressPercent = -5,
            currentPositionSeconds = -1,
            lastReadEpochMillis = -99L
        )

        val decoded = PlaybackProgressStore.decode(PlaybackProgressStore.encode(snapshot))

        assertEquals(
            BookProgressSnapshot(
                currentChapterNumber = 1,
                currentSentenceIndex = 0,
                currentChapterProgressPercent = 100,
                progressPercent = 0,
                currentPositionSeconds = 0,
                lastReadEpochMillis = 0L
            ),
            decoded
        )
    }

    @Test
    fun decode_returnsNullOnNullMalformedOrUnknownVersion() {
        assertNull(PlaybackProgressStore.decode(null))
        assertNull(PlaybackProgressStore.decode(""))
        assertNull(PlaybackProgressStore.decode("v2|1|2|3|4|5|6"))
        assertNull(PlaybackProgressStore.decode("v1|1|2|3"))
        assertNull(PlaybackProgressStore.decode("v1|abc|0|10|10|0|100"))
    }
}
