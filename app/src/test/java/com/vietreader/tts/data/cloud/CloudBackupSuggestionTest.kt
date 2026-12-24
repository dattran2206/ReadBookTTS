package com.vietreader.tts.data.cloud

import com.vietreader.tts.data.local.WordwaveLocalStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CloudBackupSuggestionTest {

    @Test
    fun parseDriveModifiedTimeMillis_validRfc3339WithoutFraction() {
        val raw = "2026-12-25T10:15:30Z"
        val expected = Instant.parse(raw).toEpochMilli()
        assertEquals(expected, GoogleDriveSyncManager.parseDriveModifiedTimeMillis(raw))
    }

    @Test
    fun parseDriveModifiedTimeMillis_validRfc3339WithFractionAndWhitespace() {
        val raw = "  2026-12-25T10:15:30.456Z  "
        val expected = Instant.parse("2026-12-25T10:15:30.456Z").toEpochMilli()
        assertEquals(expected, GoogleDriveSyncManager.parseDriveModifiedTimeMillis(raw))
    }

    @Test
    fun parseDriveModifiedTimeMillis_blankOrNullReturnsNull() {
        assertNull(GoogleDriveSyncManager.parseDriveModifiedTimeMillis(null))
        assertNull(GoogleDriveSyncManager.parseDriveModifiedTimeMillis(""))
        assertNull(GoogleDriveSyncManager.parseDriveModifiedTimeMillis("   "))
    }

    @Test
    fun parseDriveModifiedTimeMillis_malformedReturnsNull() {
        assertNull(GoogleDriveSyncManager.parseDriveModifiedTimeMillis("not-a-timestamp"))
        assertNull(GoogleDriveSyncManager.parseDriveModifiedTimeMillis("2026/12/25 10:15"))
    }

    @Test
    fun shouldSuggestRemoteBackup_trueWhenNewerBeyondThresholdAndNotDismissed() {
        val local = 1_700_000_000_000L
        val remote = local + WordwaveLocalStorage.CLOUD_BACKUP_NEWER_THRESHOLD_MS + 1L
        assertTrue(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = remote,
                localLastBackupMillis = local,
                dismissedRemoteTimestampMillis = 0L
            )
        )
    }

    @Test
    fun shouldSuggestRemoteBackup_falseWhenWithinSixtySecondThreshold() {
        val local = 1_700_000_000_000L
        assertFalse(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = local + WordwaveLocalStorage.CLOUD_BACKUP_NEWER_THRESHOLD_MS,
                localLastBackupMillis = local,
                dismissedRemoteTimestampMillis = 0L
            )
        )
        assertFalse(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = local + 30_000L,
                localLastBackupMillis = local,
                dismissedRemoteTimestampMillis = 0L
            )
        )
        assertFalse(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = local - 120_000L,
                localLastBackupMillis = local,
                dismissedRemoteTimestampMillis = 0L
            )
        )
    }

    @Test
    fun shouldSuggestRemoteBackup_falseWhenMatchesDismissedTimestamp() {
        val local = 1_700_000_000_000L
        val remote = local + 120_000L
        assertFalse(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = remote,
                localLastBackupMillis = local,
                dismissedRemoteTimestampMillis = remote
            )
        )
    }

    @Test
    fun shouldSuggestRemoteBackup_trueWhenNewerBackupArrivesAfterEarlierDismissed() {
        val local = 1_700_000_000_000L
        val dismissed = local + 120_000L
        val newerRemote = local + 300_000L
        assertTrue(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = newerRemote,
                localLastBackupMillis = local,
                dismissedRemoteTimestampMillis = dismissed
            )
        )
    }

    @Test
    fun shouldSuggestRemoteBackup_falseWhenRemoteIsNonPositive() {
        assertFalse(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = 0L,
                localLastBackupMillis = 0L,
                dismissedRemoteTimestampMillis = 0L
            )
        )
        assertFalse(
            WordwaveLocalStorage.shouldSuggestRemoteBackup(
                remoteTimestampMillis = -100L,
                localLastBackupMillis = 0L,
                dismissedRemoteTimestampMillis = 0L
            )
        )
    }
}
