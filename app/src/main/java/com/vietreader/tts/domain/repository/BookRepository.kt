package com.vietreader.tts.domain.repository

import android.content.Context
import android.net.Uri
import com.vietreader.tts.domain.model.AmbientMusicSettings
import com.vietreader.tts.domain.model.AmbientTrack
import com.vietreader.tts.domain.model.AppSettings
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.ChapterAudioCacheState
import com.vietreader.tts.domain.model.CloudBackupSuggestion
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.model.PlaybackState
import com.vietreader.tts.domain.model.PronunciationRule
import com.vietreader.tts.domain.model.ReaderMode
import com.vietreader.tts.domain.model.ReadingThemeMode
import com.vietreader.tts.domain.model.VieNeuCacheRetentionPolicy
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.model.VoiceTuningSettings
import kotlinx.coroutines.flow.StateFlow

interface BookRepository {
    val books: StateFlow<List<Book>>
    val playbackState: StateFlow<PlaybackState?>
    val selectedBookIdForDetail: StateFlow<String>
    val readerMode: StateFlow<ReaderMode>
    val voiceItems: StateFlow<List<VoiceItem>>
    val voiceTuningSettings: StateFlow<VoiceTuningSettings>
    val pronunciationRules: StateFlow<List<PronunciationRule>>
    val previewingVoiceId: StateFlow<String?>
    val appSettings: StateFlow<AppSettings>
    val sleepTimerMinutes: StateFlow<Int>
    val sleepTimerRemainingSeconds: StateFlow<Int>
    val ambientTracks: StateFlow<List<AmbientTrack>>
    val ambientMusicSettings: StateFlow<AmbientMusicSettings>
    val previewingAmbientTrackId: StateFlow<String?>
    val showOnboarding: StateFlow<Boolean>
    val chapterAudioCacheState: StateFlow<ChapterAudioCacheState>
    val newCloudBackupSuggestion: StateFlow<CloudBackupSuggestion?>

    fun initialize(context: Context)
    suspend fun importBookFromUri(context: Context, uri: Uri): Result<Book>
    fun selectBookForDetail(bookId: String)
    fun setReaderMode(mode: ReaderMode)
    fun selectBookForPlayback(bookId: String)
    fun selectChapterForPlayback(bookId: String, chapterNumber: Int, initialSentenceIndex: Int? = null)
    fun togglePlayPause()
    fun resumePlayback()
    fun pausePlayback()
    fun stopPlayback()
    fun selectSentence(sentenceIndex: Int)
    fun skipToPreviousSentence()
    fun skipToNextSentence()
    fun skipToPreviousChapter()
    fun skipToNextChapter()
    fun seekToSeconds(seconds: Int)
    fun seekByDeltaSeconds(deltaSeconds: Int)
    fun cyclePlaybackSpeed()
    fun selectVoice(voiceName: String)
    fun selectVoiceForBook(bookId: String, voiceName: String, voiceRegion: String)
    fun setDefaultVoice(voiceId: String)
    fun startVoiceDownload(voiceId: String)
    fun togglePauseVoiceDownload(voiceId: String)
    fun cancelVoiceDownload(voiceId: String)
    fun deleteDownloadedVoice(voiceId: String)
    fun updateVoiceTuning(settings: VoiceTuningSettings)
    fun resetVoiceTuning()
    fun addPronunciationRule(originalWord: String, spokenReplacement: String)
    fun deletePronunciationRule(ruleId: String)
    fun updateAppearanceSettings(themeMode: ReadingThemeMode, fontSizePx: Int)
    fun updateDrivingFontSize(fontSizeSp: Int)
    fun updateHighlightLevel(level: HighlightLevel)
    fun setKeepScreenOn(enabled: Boolean)
    fun updateAudioPlaybackSettings(autoScrollEnabled: Boolean, stopAtEndOfChapter: Boolean)
    fun updateVieNeuCachePolicy(policy: VieNeuCacheRetentionPolicy)
    suspend fun getVieNeuAudioCacheSizeBytes(): Long
    suspend fun clearVieNeuAudioCache()
    suspend fun exportCurrentChapterAudioToUri(
        context: Context,
        uri: Uri,
        chapterNumber: Int? = null
    ): Result<String>
    fun updateDefaultReadingSpeed(speed: Float)
    fun updateReadingReminder(enabled: Boolean, hour: Int, minute: Int, days: Set<Int>)
    fun updateReaderProfile(userName: String, userRoleBadge: String)
    fun completeOnboarding(userName: String, userRoleBadge: String)
    fun updateDefaultSleepTimer(minutes: Int)
    fun setSleepTimer(minutes: Int)
    fun playVoicePreview(
        sampleQuote: String,
        voiceName: String,
        speed: Float = 1.0f,
        pitch: Int = 0,
        voiceId: String? = null
    )
    fun stopVoicePreview()
    fun releaseAiVoiceEngine()
    fun startChapterPreRender()
    fun startBatchChapterPreRender(chapterCount: Int = 3)
    fun cancelChapterPreRender()
    fun toggleBookmark()
    fun deleteBookmark(bookId: String, bookmarkId: String)
    fun deleteBook(bookId: String)
    fun recordReadingTime(seconds: Long)
    fun setAmbientMusicEnabled(enabled: Boolean)
    fun setAmbientMusicVolume(volumePercent: Int)
    fun setAmbientMusicDucked(ducked: Boolean)
    fun selectAmbientTrack(trackId: String)
    fun togglePreviewAmbientTrack(trackId: String)
    fun stopAmbientPreview()
    suspend fun importAmbientTrackFromUri(context: Context, uri: Uri): Result<AmbientTrack>
    fun deleteAmbientTrack(trackId: String)
    fun exportBackupJson(): String
    fun restoreBackupFromJson(jsonString: String): Result<String>
    fun updateBackupAccountEmail(email: String)
    suspend fun syncBackupToGoogleDrive(onProgress: (String) -> Unit = {}): Result<String>
    suspend fun restoreBackupFromGoogleDrive(onProgress: (String) -> Unit = {}): Result<String>
    suspend fun checkForNewerCloudBackup()
    fun dismissCloudBackupSuggestion()
    fun getGoogleDriveSyncManager(): com.vietreader.tts.data.cloud.GoogleDriveSyncManager?
}
