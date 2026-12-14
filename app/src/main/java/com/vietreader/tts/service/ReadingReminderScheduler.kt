package com.vietreader.tts.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

object ReadingReminderScheduler {
    private const val TAG = "ReadingReminderScheduler"
    const val REQUEST_CODE_REMINDER = 2002

    fun scheduleReminder(
        context: Context,
        enabled: Boolean,
        hour: Int,
        minute: Int,
        days: Set<Int>,
        minTriggerMillis: Long = System.currentTimeMillis()
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, ReadingReminderReceiver::class.java).apply {
            action = ReadingReminderReceiver.ACTION_TRIGGER_REMINDER
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_REMINDER,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val nowMillis = System.currentTimeMillis()
        val nextTriggerMillis = if (enabled) {
            computeNextTriggerMillis(
                nowMillis = nowMillis,
                hour = hour,
                minute = minute,
                days = days,
                minTriggerMillis = minTriggerMillis
            )
        } else {
            null
        }

        if (nextTriggerMillis == null) {
            Log.d(TAG, "Cancelling reading reminder alarm")
            alarmManager.cancel(pendingIntent)
            return
        }

        Log.d(TAG, "Scheduling next reminder at ${Date(nextTriggerMillis)}")

        try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                nextTriggerMillis,
                pendingIntent
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Alarm permission denied, falling back to inexact alarm", e)
            alarmManager.set(
                AlarmManager.RTC_WAKEUP,
                nextTriggerMillis,
                pendingIntent
            )
        }
    }

    /**
     * Computes the next trigger timestamp matching one of [days] (1=Monday..7=Sunday)
     * strictly after [nowMillis] and at or after [minTriggerMillis].
     */
    internal fun computeNextTriggerMillis(
        nowMillis: Long,
        hour: Int,
        minute: Int,
        days: Set<Int>,
        minTriggerMillis: Long = nowMillis,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val validDays = days.filter { it in 1..7 }.toSet()
        if (validDays.isEmpty()) return null

        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)

        val target = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, safeHour)
            set(Calendar.MINUTE, safeMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        for (dayOffset in 0..14) {
            val isoDay = calendarDayToIsoDay(target.get(Calendar.DAY_OF_WEEK))
            val candidateMillis = target.timeInMillis
            if (isoDay in validDays && candidateMillis > nowMillis && candidateMillis >= minTriggerMillis) {
                return candidateMillis
            }
            target.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    internal fun calendarDayToIsoDay(calendarDayOfWeek: Int): Int {
        return when (calendarDayOfWeek) {
            Calendar.MONDAY -> 1
            Calendar.TUESDAY -> 2
            Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4
            Calendar.FRIDAY -> 5
            Calendar.SATURDAY -> 6
            Calendar.SUNDAY -> 7
            else -> 1
        }
    }
}
