package com.vietreader.tts.data.local

import com.vietreader.tts.data.cloud.CloudSyncCoordinator
import com.vietreader.tts.domain.model.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class WordwaveLocalStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `writeTextAtomically leaves valid target and cleans temporary files under concurrent writes`() {
        val dir = tempFolder.newFolder("storage_concurrent")
        val target = File(dir, "wordwave_library_state.json")
        val lock = Any()

        val pool = Executors.newFixedThreadPool(4)
        for (i in 1..20) {
            pool.submit {
                synchronized(lock) {
                    val payload = JSONObject().put("seq", i).toString()
                    WordwaveLocalStorage.writeTextAtomically(dir, target, payload)
                }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))

        assertTrue(target.exists())
        val parsed = JSONObject(target.readText(Charsets.UTF_8))
        assertTrue(parsed.getInt("seq") in 1..20)
        val leftoverTmps = dir.listFiles()?.filter { it.name.endsWith(".tmp") || it.name.endsWith(".bak") }.orEmpty()
        assertTrue("Expected no leftover temp files, found: $leftoverTmps", leftoverTmps.isEmpty())
    }

    @Test
    fun `quarantineCorruptFile preserves broken state file as corrupt backup`() {
        val dir = tempFolder.newFolder("storage_corrupt")
        val target = File(dir, "wordwave_library_state.json")
        target.writeText("{not-valid-json", Charsets.UTF_8)

        val quarantined = WordwaveLocalStorage.quarantineCorruptFile(target)
        assertNotNull(quarantined)
        assertTrue(quarantined!!.exists())
        assertEquals("wordwave_library_state.json.corrupt", quarantined.name)
        assertEquals("{not-valid-json", quarantined.readText(Charsets.UTF_8))
        assertFalse(target.exists())
    }

    @Test
    fun `parseRestoredSettings clamps out-of-range values safely`() {
        val sObj = JSONObject().apply {
            put("userName", "   ")
            put("fontSizePx", 99)
            put("drivingFontSizeSp", 5)
            put("defaultSpeed", 9.5)
            put("reminderHour", 42)
            put("reminderMinute", -3)
            put("reminderDays", JSONArray(listOf(0, 2, 8, 5)))
            put("defaultSleepTimerMinutes", 9999)
        }
        val defaults = AppSettings(userName = "Minh")
        val restored = CloudSyncCoordinator.parseRestoredSettings(
            sObj = sObj,
            currentSettings = defaults,
            backupTimestamp = 123456L,
            fallbackEmail = "user@example.com"
        )

        assertEquals("Minh", restored.userName)
        assertEquals(24, restored.fontSizePx)
        assertEquals(24, restored.drivingFontSizeSp)
        assertEquals(2.0f, restored.defaultSpeed)
        assertEquals(23, restored.reminderHour)
        assertEquals(0, restored.reminderMinute)
        assertEquals(setOf(2, 5), restored.reminderDays)
        assertEquals(480, restored.defaultSleepTimerMinutes)
        assertEquals("user@example.com", restored.backupAccountEmail)
    }

    @Test
    fun `resolveStoredVoiceMetadata preserves VieNeu voices without matching system vie substring`() {
        val (myDuyenName, myDuyenRegion) = WordwaveLocalStorage.resolveStoredVoiceMetadata("Mỹ Duyên (VieNeu)")
        assertEquals("Mỹ Duyên (VieNeu)", myDuyenName)
        assertTrue(myDuyenRegion.startsWith("AI"))

        val (haiDangName, _) = WordwaveLocalStorage.resolveStoredVoiceMetadata("Hải Đăng (VieNeu)")
        assertEquals("Hải Đăng (VieNeu)", haiDangName)

        val (sys2Name, _) = WordwaveLocalStorage.resolveStoredVoiceMetadata("vi-vn-x-vie-local")
        assertEquals("Giọng hệ thống 2", sys2Name)
    }

    @Test
    fun `resolveEffectiveStreakDays keeps today and yesterday and resets on gaps or invalid dates`() {
        val today = LocalDate.of(2026, 12, 25)
        assertEquals(14, WordwaveLocalStorage.resolveEffectiveStreakDays(14, "2026-12-25", today))
        assertEquals(14, WordwaveLocalStorage.resolveEffectiveStreakDays(14, "2026-12-24", today))
        assertEquals(0, WordwaveLocalStorage.resolveEffectiveStreakDays(14, "2026-12-23", today))
        assertEquals(0, WordwaveLocalStorage.resolveEffectiveStreakDays(14, "2026-12-26", today))
        assertEquals(0, WordwaveLocalStorage.resolveEffectiveStreakDays(14, "", today))
        assertEquals(0, WordwaveLocalStorage.resolveEffectiveStreakDays(14, "invalid-date", today))
        assertEquals(0, WordwaveLocalStorage.resolveEffectiveStreakDays(0, "2026-12-25", today))
    }

    @Test
    fun `computeUpdatedStreakDays handles same day, consecutive day, and gaps`() {
        val today = LocalDate.of(2026, 12, 25)
        assertEquals(5, WordwaveLocalStorage.computeUpdatedStreakDays(5, "2026-12-25", today))
        assertEquals(6, WordwaveLocalStorage.computeUpdatedStreakDays(5, "2026-12-24", today))
        assertEquals(1, WordwaveLocalStorage.computeUpdatedStreakDays(14, "2026-12-22", today))
        assertEquals(1, WordwaveLocalStorage.computeUpdatedStreakDays(14, "2026-12-26", today))
        assertEquals(1, WordwaveLocalStorage.computeUpdatedStreakDays(0, "", today))
        assertEquals(1, WordwaveLocalStorage.computeUpdatedStreakDays(7, "bad-date", today))
    }
}
