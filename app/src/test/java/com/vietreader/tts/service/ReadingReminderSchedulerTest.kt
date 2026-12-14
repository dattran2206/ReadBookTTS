package com.vietreader.tts.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ReadingReminderSchedulerTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun calAt(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int, second: Int = 0, ms: Int = 0): Long {
        return Calendar.getInstance(utc).apply {
            set(year, monthZeroBased, day, hour, minute, second)
            set(Calendar.MILLISECOND, ms)
        }.timeInMillis
    }

    @Test
    fun `skips unselected days and picks next matching weekday`() {
        // 2026-12-07 is Monday (isoDay = 1), 10:00 AM
        val now = calAt(2026, Calendar.DECEMBER, 7, 10, 0)
        // Schedule for Wednesday (3) and Friday (5) at 21:00
        val trigger = ReadingReminderScheduler.computeNextTriggerMillis(
            nowMillis = now,
            hour = 21,
            minute = 0,
            days = setOf(3, 5),
            timeZone = utc
        )
        val expected = calAt(2026, Calendar.DECEMBER, 9, 21, 0) // Wednesday
        assertEquals(expected, trigger)
    }

    @Test
    fun `wraps around to next week when today time passed and only today selected`() {
        // 2026-12-07 is Monday at 21:05
        val now = calAt(2026, Calendar.DECEMBER, 7, 21, 5)
        val trigger = ReadingReminderScheduler.computeNextTriggerMillis(
            nowMillis = now,
            hour = 21,
            minute = 0,
            days = setOf(1),
            timeZone = utc
        )
        val expected = calAt(2026, Calendar.DECEMBER, 14, 21, 0) // Next Monday
        assertEquals(expected, trigger)
    }

    @Test
    fun `early fire at 20_59_59_950 reschedules to next day instead of 50ms later`() {
        // Fired 50ms early on Monday 20:59:59.950
        val now = calAt(2026, Calendar.DECEMBER, 7, 20, 59, second = 59, ms = 950)
        val trigger = ReadingReminderScheduler.computeNextTriggerMillis(
            nowMillis = now,
            hour = 21,
            minute = 0,
            days = setOf(1, 2, 3, 4, 5, 6, 7),
            minTriggerMillis = now + 60_000L,
            timeZone = utc
        )
        val expected = calAt(2026, Calendar.DECEMBER, 8, 21, 0) // Tuesday
        assertEquals(expected, trigger)
    }

    @Test
    fun `returns null when days is empty or invalid`() {
        val now = calAt(2026, Calendar.DECEMBER, 7, 10, 0)
        assertNull(ReadingReminderScheduler.computeNextTriggerMillis(now, 21, 0, emptySet(), timeZone = utc))
        assertNull(ReadingReminderScheduler.computeNextTriggerMillis(now, 21, 0, setOf(0, 8), timeZone = utc))
    }
}
